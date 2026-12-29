package dev.limao.cloudvinyl.client;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import static dev.limao.cloudvinyl.client.RoomReverb.*;

/** Bounded observations on the game thread. No world references reach the audio thread. */
final class RoomSampler {
    // Opposite rays are adjacent. Their sum changes much less than the
    // nearest wall distance as the listener walks across the same room.
    private static final int[] DX={1,-1,0,0, 1,-1,-1,1};
    private static final int[] DZ={0,0,1,-1, 1,-1,1,-1};
    static final int ROCK=256, LEAVES=512;

    // -1: unavailable, 0: transparent, low byte: response index or untagged reflection, other bits: material.
    @FunctionalInterface interface Surface {
        int at(int x,int y,int z);
        default double[] boxes(int surface) {return null;}
    }
    static final class World implements Surface {
        private ClientLevel level;
        final BlockPos.MutableBlockPos block=new BlockPos.MutableBlockPos();
        private LevelChunk last;
        private int cx,cz;
        World bind(ClientLevel level) { this.level=level;return this; }
        private final BlockAcoustics cache=new BlockAcoustics();
        void release() {last=null;level=null;cache.trim();}
        void reset() {release();cache.clear();}
        @Override public double[] boxes(int surface) {return cache.geometry.get(surface);}
        @Override public int at(int x,int y,int z) {
            if (last==null || x>>4!=cx || z>>4!=cz) {
                cx=x>>4;cz=z>>4;
                last=level.getChunkSource().getChunk(cx,cz,ChunkStatus.FULL,false);
                if (last==null) return -1;
            }
            var state=last.getBlockState(block.set(x,y,z));
            if (state.isAir()) return 0;
            int value=cache.resolve(state,last,block);
            if (value==AcousticMaterial.WATER.code || value==AcousticMaterial.LAVA.code) {
                // Capture actual flowing level. VoxelRay checks continuity above
                // only when a segment passes through the top of a liquid cell.
                int height=Math.clamp(Math.round(state.getFluidState().getOwnHeight()*16),1,16);
                return value|VoxelRay.panel(2,0,height);
            }
            return value;
        }
    }
    private static int boundary(int surface) {
        if (surface<=0) return surface;
        return AcousticMaterial.permeable(surface) ||
            (surface&(VoxelRay.POROUS|VoxelRay.THIN))==VoxelRay.POROUS?0:surface;
    }
    private static boolean solid(int hit) {return hit>0 && (hit&LEAVES)==0;}
    private static boolean across(Surface blocks,int x,int y,int z,int dx,int dz) {
        return solid(boundary(blocks.at(x+dx,y,z+dz))) || solid(boundary(blocks.at(x-dx,y,z-dz)));
    }
    // The coarse room survey needs a stretch of wall, not a single cabinet,
    // hanging speaker or post. The exact path tracer still tests every face.
    private static boolean supported(Surface blocks,int x,int y,int z,int dx,int dz) {
        if (dx==0 && dz==0)
            return across(blocks,x,y,z,1,0) && across(blocks,x,y,z,0,1);
        return dz!=0 && across(blocks,x,y,z,1,0) || dx!=0 && across(blocks,x,y,z,0,1)
            || dx!=0 && dz!=0 && across(blocks,x,y,z,dx,-dz);
    }
    static Room emitter(Surface blocks,int x,int y,int z,double earY,Space space) {
        // A flush-mounted record would otherwise survey the inside of the
        // ceiling or floor. Only move the survey, never the actual emitter.
        int side=earY<y+.5?-1:1;
        if (boundary(blocks.at(x,y+side,z))==0) {
            int adjacent=0;
            for (int i=0;i<4 && adjacent+4-i>=3;i++)
                if (solid(boundary(blocks.at(x+DX[i],y,z+DZ[i])))) adjacent++;
            if (adjacent>=3) y+=side;
        }
        // A 14-block source scan would see no side walls at all in the
        // centre of a large auditorium or a vault of the same dimensions.
        // Extend only when the shared listener survey found such a space.
        return measure(blocks,x,y,z,false,space==Space.HALL || space==Space.CAVE?48:14);
    }
    static Room measure(ClientLevel level,BlockPos origin,boolean listener) {
        return measure(new World().bind(level),origin.getX(),origin.getY(),origin.getZ(),listener);
    }

    static Room measure(Surface blocks,int x,int y,int z,boolean listener) {
        return measure(blocks,x,y,z,listener,listener?32:14);
    }
    private static Room measure(Surface blocks,int x,int y,int z,boolean listener,int range) {
        int directions=listener?8:4;
        int sides=0,slopes=0,leaves=0,rocks=0,hits=0,total=0;
        int ceiling=0,cover=0,floor=0,ground=0,clearBelow=0;
        float near=range,first=0,width=2*range,depth=0;
        float east=0,west=0,south=0,north=0;
        // Vertical, floor, horizontal, then four sloped rays to distinguish
        // a roof from a beam and a cave mouth from a fully enclosed space.
        for (int ray=-2;ray<directions+(listener?4:0);ray++) {
            boolean slope=ray>=directions;
            int axis=slope?ray-directions:ray;
            int dx=axis<0?0:DX[axis],dz=axis<0?0:DZ[axis];
            int dy=ray==-2?-1:ray==-1 || slope?1:0;
            // Spend the longer rays only under a high roof. An open field
            // still uses one short shared listener scan for every jukebox.
            int reach=listener && ceiling>0 && ceiling+Math.max(floor,clearBelow)-1>=6?48:range;
            int limit=ray==-2?8:ray>=4 && reach==range?reach*3/4:reach;
            int step=1,hit=0,ignored=0;
            for (;step<=limit;step++) {
                int rx=x+step*dx,ry=y+step*dy,rz=z+step*dz;
                hit=boundary(blocks.at(rx,ry,rz));
                if (solid(hit) && !slope && ignored<2 && !supported(blocks,rx,ry,rz,dx,dz)) {
                    ignored++;hit=0;
                }
                // The doorway defines a room boundary in both positions.
                // The segment tracer separately tests the swung panel.
                if (hit!=0) break; // also stop at the first missing chunk
            }
            if (ray==-2) {
                if (hit>0) {floor=step;ground=AcousticResponse.percent(hit);}
                else clearBelow=step-1;
                continue;
            }
            if (!slope && ray>=0) {
                float length=(hit>0?step-.5f:limit)*(ray>=4?1.414214f:1);
                if ((ray&1)==0) first=length;
                else {
                    float span=first+length;
                    // At a corner one diagonal can hit both adjacent walls
                    // immediately. Use cardinal spans for width, and use
                    // diagonals to find the long axis of a rotated passage.
                    if (ray<4) width=Math.min(width,span);
                    depth=Math.max(depth,span);
                }
                if (hit>0 && (hit&LEAVES)==0) {
                    near=Math.min(near,length);
                    switch (ray) {
                        case 0 -> east=length;
                        case 1 -> west=length;
                        case 2 -> south=length;
                        case 3 -> north=length;
                    }
                }
            }
            if (hit<=0) continue;
            if ((hit&LEAVES)!=0) {leaves++;continue;}
            if ((hit&ROCK)!=0) rocks++;
            total+=AcousticResponse.percent(hit);
            hits++;
            if (ray==-1) {
                ceiling=step;
                // A short downward miss in an open field costs nothing more.
                // Under a roof it is a lower bound on height, not a 1 m floor.
                if (floor==0 && clearBelow==8) {
                    for (int down=9;down<=(listener?48:range);down++) {
                        int surface=boundary(blocks.at(x,y-down,z));
                        if (surface<0) break;
                        if (surface>0) {
                            floor=down;ground=AcousticResponse.percent(surface);break;
                        }
                        clearBelow=down;
                    }
                }
                // Check overburden only at an actual ceiling. Never use Y or
                // the dimension name to decide if the listener is underground.
                cover=(hit&ROCK)!=0?1:0;
                for (int j=1;j<=4;j++) {
                    int above=boundary(blocks.at(x,y+step+j,z));
                    if (above<=0 || (above&LEAVES)!=0) break;
                    if ((above&ROCK)!=0) cover++;
                }
            } else if (slope) slopes++;
            else sides++;
        }
        if (hits+floor+leaves==0) return Room.OPEN;
        float walls=sides/(float)directions;
        int floorDepth=Math.max(1,Math.max(floor,clearBelow));
        if (listener && walls>=.5f && width>=10 && depth>=14 && (ceiling==0 || ceiling+floorDepth-1<6)) {
            // A single vertical ray may catch a low crossbeam, chandelier,
            // or skylight. Check clear positions on either side. The extra
            // probes stop at the first obstruction or missing chunk.
            int roofs=0,roofSum=0,material=0;
            for (int i=0;i<4;i++) {
                float side=switch(i) {case 0->east;case 1->west;case 2->south;default->north;};
                if (side>0 && side<3) continue;
                int rx=x+3*DX[i],rz=z+3*DZ[i];
                for (int dy=1;dy<=48;dy++) {
                    int surface=boundary(blocks.at(rx,y+dy,rz));
                    if (surface==0) continue;
                    if (surface>0 && (surface&LEAVES)==0 && dy+floorDepth-1>=6) {
                        roofs++;
                        roofSum+=dy;
                        material+=AcousticResponse.percent(surface);
                    }
                    break;
                }
            }
            if (roofs>=2) {
                ceiling=Math.round(roofSum/(float)roofs);
                total+=material/roofs;
                hits++;
                cover=0;
            }
        }
        float hard=hits==0?ground*.01f:total/(hits*100f);
        float canopy=Math.min(1,leaves/(listener?4f:2f));
        float overhead=ceiling>0?(listener?.6f+.1f*slopes:1):0;
        float enclosed=overhead*(.18f+.82f*walls);
        float height=ceiling==0?range:Math.max(1,ceiling+floorDepth-1);
        boolean buried=cover>=3 && rocks>=hits*.35f;
        boolean narrow=width<=7 && depth>=Math.max(width*2.65f,13);
        Space space;
        if (ceiling==0 || walls<.35f || (listener && slopes<2)) {
            space=canopy>=.5f?Space.FOREST:walls>=.25f || ceiling>0?Space.CLIFF:Space.FIELD;
        } else if (narrow) space=Space.TUNNEL;
        else if (buried) space=Space.CAVE;
        else if (height>=6 && width>=10 && depth>=14 && walls>=.625f) space=Space.HALL;
        else space=Space.ROOM;
        return new Room(space,enclosed,hard,width,depth,height,near,walls,
            Math.max(.5f,floorDepth-.5f),ground*.01f,canopy,new Walls(east,west,south,north));
    }
}
