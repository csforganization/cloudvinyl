package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;

import static dev.limao.cloudvinyl.client.AcousticMaterial.*;
import static dev.limao.cloudvinyl.client.AcousticPaths.Route.*;
import static dev.limao.cloudvinyl.client.RoomSampler.*;
import static org.junit.jupiter.api.Assertions.*;

class MaterialResponseTest {
    private static VoxelRay trace(Surface world,double y) {
        var ray=new VoxelRay();ray.diffuse();
        ray.cast(world,.5,y,-3.5,.5,y,4.5,true);
        return ray;
    }
    @Test void materialTransmissionIsOrderedAndIntegratesEveryLayer() {
        float last=0;
        for (var m:new AcousticMaterial[]{GRILLE,GLASS,STONE,TIMBER,FABRIC}) {
            var r=trace((x,y,z)->z==0?m.code:0,.5);
            assertTrue(r.loss()>last);last=r.loss();
            assertEquals(1,r.layers);assertSame(m,r.first);
        }
        var forward=trace((x,y,z)->z==0?GLASS.code:z==1?FABRIC.code:0,.5);
        var reverse=trace((x,y,z)->z==1?GLASS.code:z==0?FABRIC.code:0,.5);
        assertEquals(2,forward.layers);
        assertEquals(forward.loss(),reverse.loss(),.00001);
        assertTrue(forward.loss()>last);
        assertEquals(FABRIC,reverse.first);
        assertEquals(2,forward.thickness,1e-5);
    }
    @Test void aSlopedRayDoesNotPayForTheSameInterfaceTwice() {
        var ray=new VoxelRay();ray.diffuse();
        ray.cast((x,y,z)->z==0?STONE.code:0,.5,1.62,-3.5,.5,.5,4.5,true);
        assertEquals(1,ray.layers);assertTrue(ray.thickness>1 && ray.thickness<1.1);
        var continuous=trace((x,y,z)->z==0 || z==1?GLASS.code:0,.5);
        var gapped=trace((x,y,z)->z==0 || z==2?GLASS.code:0,.5);
        assertEquals(1,continuous.layers);assertEquals(2,gapped.layers);
        assertEquals(continuous.loss(),gapped.loss(),.00001);
    }
    @Test void glassPanelAndWaterloggedSlabAreVolumesNotCubes() {
        var pane=trace((x,y,z)->z==0?GLASS.code|VoxelRay.panel(3,7,9):0,.5);
        assertEquals(.125,pane.thickness,.00001);
        Surface slab=(x,y,z)->z==0?WET|TIMBER.code|VoxelRay.panel(2,0,8):0;
        var below=trace(slab,.25);var above=trace(slab,.75);
        assertSame(TIMBER,below.first);
        assertEquals(1,below.thickness,.00001);assertEquals(0,below.liquidMetres);
        assertSame(WATER,above.first);
        assertEquals(1,above.liquidMetres,.00001);assertEquals(0,above.thickness);
    }
    @Test void flowHeightInterfacesAndBulkDistinguishAirWaterAndLava() {
        Surface river=(x,y,z)->z>=0 && z<3 && y==0?WATER.code|VoxelRay.panel(2,0,8):0;
        var air=trace(river,.75);var wet=trace(river,.35);
        assertEquals(0,air.loss());assertEquals(0,air.liquidMetres);
        assertEquals(3,wet.liquidMetres,.00001);assertEquals(1,wet.layers);
        assertEquals(0,wet.material);
        var lava=trace((x,y,z)->z>=0 && z<3?LAVA.code:0,.35);
        assertTrue(lava.loss()>wet.loss());
        var deep=trace((x,y,z)->z>=0 && z<3?WATER.code|VoxelRay.panel(2,0,14):0,.95);
        assertEquals(3,deep.liquidMetres,.00001);
        assertEquals(RoomReverb.Space.FIELD,measure((x,y,z)->WATER.code,0,1,0,true).space());
    }
    @Test void raysCanReflectFromEitherSideOfAFluidSurface() {
        var ray=new VoxelRay();ray.diffuse();ray.boundaries=true;
        Surface pond=(x,y,z)->y==0?WATER.code|VoxelRay.panel(2,0,14):0;
        assertSame(WATER,of(ray.cast(pond,.4,2,.4,.5,0,.5,false)));
        assertEquals(.875,ray.hitY,.0001);assertEquals(2,ray.face);
        assertSame(WATER,of(ray.cast(pond,.4,.3,.4,.5,2,.5,false)));
        assertEquals(.875,ray.hitY,.0001);assertEquals(-2,ray.face);
    }
    @Test void nonOverlappingVoxelBoxesLeaveGapsForSound() {
        var geo=new AcousticGeometry();
        int mask=geo.store(new double[]{0,0,0,.45,1,.15, .55,0,0,1,1,.15, 0,0,.9,1,.25,1});
        var map=new Surface() {
            public int at(int x,int y,int z) {return z==0?TIMBER.code|mask:0;}
            public double[] boxes(int value) {return geo.get(value);}
        };
        var open=trace(map,.7);var step=trace(map,.1);
        assertEquals(0,open.thickness);assertEquals(.1,step.thickness,.00001);assertEquals(.9,step.hitZ,.00001);
        var r=new VoxelRay();r.diffuse();
        r.cast(map,.20,.15,-2,.20,.15,2,true);
        assertEquals(.25,r.thickness,.00001);assertEquals(0,r.hitZ,.00001);
        assertEquals(-3,r.face);
    }
    private static AcousticField field(AcousticMaterial material) {
        var f=new AcousticField();f.start(.25,1.6,.25);
        f.advance((x,y,z)->y<0 || y>6 || Math.abs(x)>6 || Math.abs(z)>8?material.code:0,24);
        return f;
    }
    private static RoomReverb.Profile auditorium(AcousticMaterial lining, boolean open) {
        Surface blocks=(x,y,z)->y<0?EARTH.code:
            y==14 || Math.abs(x)==12 || Math.abs(z)==22 && (!open || z>0)?lining.code:0;
        var ear=measure(blocks,0,1,-2,true);
        var source=measure(blocks,0,0,2,false);
        var base=RoomReverb.Profile.between(ear,source,4.154,false,.65f);
        var f=new AcousticField();
        f.start(.5,1.62,-1.5);
        f.advance(blocks,f.paths);
        return new AcousticPaths().trace(blocks,f,ear,base,.65f,.5,1.62,-1.5,0,0,2).profile();
    }
    @Test void tracedAuditoriumPreservesTimberDecayWithoutMaskingMaterialAndOpenings() {
        var oak=auditorium(TIMBER,false);
        var wool=auditorium(FABRIC,false);
        var open=auditorium(TIMBER,true);
        assertEquals(RoomReverb.Space.HALL,oak.space());
        assertTrue(oak.decaySec()>1.8f && oak.decaySec()<2.3f,oak::toString);
        assertTrue(wool.decaySec()<oak.decaySec()*.5f && wool.pattern().tail()<oak.pattern().tail());
        assertTrue(open.decaySec()<oak.decaySec() && open.wet()<oak.wet());
        assertTrue(auditorium(POLISHED,false).decaySec()>oak.decaySec());
    }
    @Test void roughScatteringIsRepeatableAndSoftSurfacesAbsorbMore() {
        var smooth=field(POLISHED);var rough=field(BRICK);var second=field(BRICK);
        var soft=field(FABRIC);
        assertTrue(smooth.returnEnergy>rough.returnEnergy && rough.returnEnergy>soft.returnEnergy);
        assertTrue(soft.absorption>rough.absorption && rough.roughness>smooth.roughness);
        assertNotEquals(smooth.nodes[1].x,rough.nodes[1].x);
        for (int i=0;i<rough.nodes.length;i++) {
            assertEquals(rough.nodes[i].x,second.nodes[i].x);
            assertEquals(rough.nodes[i].distance,second.nodes[i].distance);
            assertTrue(rough.nodes[i].energy>=0 && rough.nodes[i].energy<=1);
        }
    }
    @Test void optionalSketchPreservesTheResultAndAllPortalSegments() {
        var blocks=AcousticPathsTest.wall(0,2);
        var tracer=new AcousticPaths();var sketch=new AcousticSketch();
        var ear=measure(blocks,0,1,-4,true);
        var base=RoomReverb.Profile.between(ear,ear,8,false,1);
        int[] n={0};
        Surface map=(x,y,z)->{n[0]++;return blocks.at(x,y,z);};
        var before=tracer.trace(map,null,ear,base,1,.5,1.62,-3.5,0,0,4);
        int reads=n[0];
        var after=tracer.trace(map,null,ear,base,1,.5,1.62,-3.5,0,0,4,sketch);
        assertEquals(2*reads,n[0]);assertEquals(before,after);
        assertEquals(EDGE,after.route());assertEquals(4,sketch.points);
        assertTrue(sketch.hit);assertTrue(sketch.path[5]<0 && sketch.path[8]>1);
    }

    @Test void importedValuesSurvivePackedGeometryAndRetainCrystalGain() {
        assertEquals(121,AcousticResponse.count());
        var rock=AcousticResponse.of(STONE.code|ROCK|WET|VoxelRay.panel(3,0,8));
        assertEquals(.05f,rock.absorption);assertEquals(.3f,rock.roughness);assertEquals(.8f,rock.hfGain);
        var wool=AcousticResponse.of(FABRIC.code);
        assertEquals(.9f,wool.absorption);assertEquals(.9f,wool.roughness);assertEquals(.05f,wool.hfGain);
        assertEquals(2,AcousticResponse.of(CRYSTAL.code).hfGain);
        assertEquals(0,AcousticResponse.of(SNOW.withResponse(AcousticResponse.index("POWDER_SNOW"))).hfGain);
        var fallback=AcousticResponse.of(METAL.withResponse(AcousticResponse.index("UNREGISTERED")));
        assertEquals(.05f,fallback.absorption);assertEquals(.5f,fallback.roughness);assertEquals(.8f,fallback.hfGain);
        assertEquals(99,AcousticResponse.percent(GLASS.code));assertEquals(49,AcousticResponse.percent(49|ROCK));
        assertEquals(0,UNTAGGED.code);
    }
    @Test void fieldUsesAbsorptionOnceAtEachBounceAndWeightsTheHighBand() {
        var quartz=field(CRYSTAL);var wood=field(TIMBER);var wool=field(FABRIC);
        assertTrue(quartz.hfGain>1);assertTrue(wood.hfGain>wool.hfGain);
        for (int n=0;n<3;n++) {
            assertEquals(Math.pow(.8,n+1),wood.nodes[n].energy,.00001);
            assertEquals(Math.pow(.4,n+1),wood.nodes[n].high,.00001);
        }
        assertEquals(.2f,wood.absorption,.0001);assertEquals(.5f,wood.roughness,.0001);
    }
}
