package dev.limao.cloudvinyl.client;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static dev.limao.cloudvinyl.client.StageOptics.*;

class StageOpticsTest {
    @Test void columnsMemoizeOnlyKnownOpaqueCubesAndTransparentMedia() {
        int[] reads={0};
        int[] cells={0,AcousticMaterial.ICE.code,AcousticMaterial.GLASS.code|VoxelRay.panel(1,7,9),
            AcousticMaterial.WATER.code|VoxelRay.panel(2,0,15),AcousticMaterial.TIMBER.code,
            AcousticMaterial.STONE.code|RoomSampler.ROCK,-1};
        var grid=new LightGrid((x,y,z)->{reads[0]++;return cells[y];});
        grid.begin(100,9);
        for (int i=0;i<3;i++) {
            for (int y=0;y<4;y++) assertEquals(0,grid.at(-20,y,-30));
            for (int y=4;y<6;y++) assertEquals(AcousticMaterial.STONE.code,grid.at(-20,y,-30));
            assertEquals(-1,grid.at(-20,6,-30));
        }
        assertEquals(9,reads[0]);
        cells[6]=0;
        assertEquals(0,grid.at(-20,6,-30));
        assertEquals(10,reads[0]);
    }
    @Test void negativeColumnsHeightBoundariesAndHashCollisionsNeverAlias() {
        var grid=new LightGrid((x,y,z)->x==-1 && z==-1 && (y==-64 || y==-1)?AcousticMaterial.STONE.code:0);
        grid.begin(1,1);
        for (int i=0;i<2;i++) {
            assertTrue(grid.at(-1,-1,-1)>0);
            assertTrue(grid.at(-1,-64,-1)>0);
            assertEquals(0,grid.at(-1,-63,-1));
            assertEquals(0,grid.at(-1,0,-1));
            assertEquals(0,grid.at(-1,63,-1));
            assertEquals(0,grid.at(-1,-128,-1));
            assertTrue(grid.at(-1,-64,-1)>0);
            assertEquals(0,grid.at(31,-64,-1));
            assertTrue(grid.at(-1,-1,-1)>0);
            assertEquals(0,grid.at(-1,-1,-33));
        }
    }
    @Test void worldChangesTimeReversalAndTimeoutInvalidateKnownCells() {
        int[] reads={0},cell={0};
        var grid=new LightGrid((x,y,z)->{reads[0]++;return cell[0];});
        grid.begin(100,5);assertEquals(0,grid.at(0,0,0));
        grid.begin(149,5);assertEquals(0,grid.at(0,0,0));
        assertEquals(1,reads[0]);
        cell[0]=AcousticMaterial.STONE.code;
        grid.begin(150,5);assertTrue(grid.at(0,0,0)>0);
        cell[0]=0;
        grid.begin(150,6);assertEquals(0,grid.at(0,0,0));
        cell[0]=AcousticMaterial.STONE.code;
        grid.begin(140,6);assertTrue(grid.at(0,0,0)>0);
        grid.invalidate();
        cell[0]=0;
        grid.begin(141,6);assertEquals(0,grid.at(0,0,0));
        assertEquals(5,reads[0]);
    }
    @Test void partialShapesAreNeverReusedAcrossWorldQueries() {
        var geometry=new AcousticGeometry();
        var boxes=new double[]{.125,0,.125,.875,1,.875};
        int[] shape={geometry.store(boxes)};
        var grid=new LightGrid(new RoomSampler.Surface() {
            public int at(int x,int y,int z) {return AcousticMaterial.METAL.code|shape[0];}
            public double[] boxes(int cell) {return geometry.get(cell);}
        });
        grid.begin(0,0);
        int sample=grid.at(5,-60,4);
        assertSame(boxes,grid.boxes(sample));
        geometry.clear();
        shape[0]=VoxelRay.panel(2,0,8);
        assertEquals(AcousticMaterial.STONE.code|shape[0],grid.at(5,-60,4));
        shape[0]=VoxelRay.panel(1,13,16)|VoxelRay.THIN;
        assertEquals(AcousticMaterial.STONE.code|shape[0],grid.at(5,-60,4));
    }
    @Test void calmFixedApertureDoesNotChangeOnBeatButFullMotionDoes() {
        var first=BeatTrack.Pulse.STILL;
        var beat=new BeatTrack.Pulse(.85f,.3f,.6f,0,0,0,0,500);
        assertEquals(fixedSpread(first,true),fixedSpread(beat,true));
        assertNotEquals(fixedSpread(first,false),fixedSpread(beat,false));
    }

    @Test void everyMountHitsItsOwnPlaneAtTheCorrectDistance() {
        for (var mount: Direction.values()) for(boolean full:new boolean[]{false,true}) {
            var c=trace(BlockPos.ZERO,mount,new Aim(0,0,.1f),64,full,
                (x,y,z)->x*mount.getStepX()+y*mount.getStepY()+z*mount.getStepZ()>=9?AcousticMaterial.STONE.code:0,
                new VoxelRay());
            assertEquals(full?25:13,c.depth.length);
            for (int i=0;i<c.depth.length;i++) {
                assertTrue(c.samePlane(0,i));
                assertEquals(8.5-PIVOT-LENS,c.depth[i],.0001);
                assertEquals(c.depth[i],c.stop(c.u(i),c.v(i)),.0001);
            }
        }
    }
    @Test void aSpotCrossingACornerMeetsOnTheSharedEdge() {
        var cone=trace(BlockPos.ZERO,Direction.UP,new Aim(0,.78f,.13f),64,true,
            (x,y,z)->y>=8 || z>=8?AcousticMaterial.STONE.code:0,new VoxelRay());
        int seams=0;
        for(int i=1;i<cone.depth.length;i++) {
            if (cone.samePlane(i,0)) {
                assertEquals(cone.depth[i],cone.surface(0,i,1),.0001);
                continue;
            }
            float f=cone.split(0,i);
            assertTrue(f>=0 && f<=1);
            assertEquals(1,f+cone.split(i,0),.0001);
            assertEquals(cone.surface(0,i,f),cone.surface(i,0,1-f),.0001);
            seams++;
        }
        assertTrue(seams>=6);
    }
    @Test void aWallThatOnlyCatchesThePenumbraHasAContinuousFootprint() {
        var c=trace(new BlockPos(0,-49,1),Direction.DOWN,new Aim(0,0,.125f),64,true,
            (x,y,z)->y<=-61 || z==2 && y<=-55?AcousticMaterial.STONE.code:0,new VoxelRay());
        assertTrue(c.mixed);
        var f=c.footprint;
        assertNotNull(f);
        boolean left=false,right=false;
        for(int i=0;i<f.size;i+=LightFootprint.STRIDE) {
            if (Math.abs(f.data[i+2]+.5f)<.015 && Math.abs(f.data[i])<.51 && f.data[i+1]>9 && f.data[i+5]>0) {
                if (f.data[i]<0) left=true;
                else right=true;
            }
        }
        assertTrue(left && right);
    }
    @Test void anUnknownChunkIsNotALightReceiver() {
        var c=trace(BlockPos.ZERO,Direction.EAST,new Aim(0,0,.12f),100,true,
            (x,y,z)->x>=16?-1:0,new VoxelRay());
        assertFalse(c.hasReceiver());
        for(int i=0;i<c.depth.length;i++) {
            assertEquals(0,c.faces[i]);
            assertEquals(15.5-PIVOT-LENS,c.depth[i],.001);
        }
    }
    @Test void aGrazingHitStillDrawsEvenWhenTheCentreMisses() {
        var c=trace(BlockPos.ZERO,Direction.UP,new Aim(0,0,.12f),32,true,
            (x,y,z)->x>=2 && y>=8?AcousticMaterial.STONE.code:0,new VoxelRay());
        assertEquals(0,c.faces[0]);
        assertTrue(c.hasReceiver());
        assertFalse(trace(BlockPos.ZERO,Direction.UP,new Aim(0,0,.12f),32,true,
            (x,y,z)->0,new VoxelRay()).hasReceiver());
    }
    @Test void overdueLightsGetFramesWithoutBreakingTheMobileOrDesktopBudget() {
        for(int rays:new int[]{128,416}) {
            var q=new Budget();
            var lamps=new Budget.Ticket[128];
            var last=new int[lamps.length];
            for(int i=0;i<lamps.length;i++) lamps[i]=new Budget.Ticket();
            for(int frame=1;frame<=80;frame++) {
                q.begin(rays);
                int used=0;
                for(int i=0;i<lamps.length;i++) {
                    int n=q.claim(lamps[i],rays>128);
                    used+=n;
                    if(n!=0) last[i]=frame;
                    assertTrue(frame-last[i]<=15,"starvation at "+i);
                }
                assertTrue(used<=rays && used>rays-13);
            }
            for(var lamp:lamps) lamp.discard();
            q.begin(rays);
            assertEquals(25,q.claim(new Budget.Ticket(),true));
        }
    }
}
