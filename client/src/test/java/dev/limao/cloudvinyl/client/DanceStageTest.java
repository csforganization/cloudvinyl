package dev.limao.cloudvinyl.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DanceStageTest {
    private final DanceStage.Layout layout=new DanceStage.Layout();
    private final DanceStage.Participation entry=new DanceStage.Participation();

    @Test void indexedQueriesMatchAllLampsIncludingMovingActorsAndFalloff() {
        var random=new Random(1735);
        for (int channels:new int[]{1,4,17}) {
            var shows=new ArrayList<DanceStage.Show>();
            for (int i=0;i<channels;i++) shows.add(new DanceStage.Show(100-i));
            for (int i=0;i<259;i++) shows.get(i%channels).add(new BlockPos(
                random.nextInt(-80,81),random.nextInt(-30,31),random.nextInt(-60,61)));
            layout.rebuild(shows);
            for (int i=0;i<4096;i++) {
                Vec3 pos=new Vec3(random.nextDouble(-95,95),random.nextDouble(-40,40),random.nextDouble(-80,80));
                double range=i%3==0?64:i%3==1?12:7;
                double nearest=range*range;
                DanceStage.Show best=null;
                for (var show:shows) for (var lamp:show.lamps) {
                    double d=lamp.distToCenterSqr(pos);
                    if (d<nearest || d==nearest && best!=null && show.run<best.run) {
                        best=show;
                        nearest=d;
                    }
                }
                double edge=Math.min(2,range*.2);
                float weight=best==null?1:(float)Math.min(1,(range-Math.sqrt(nearest))/edge);
                entry.locate(layout,pos,range,i/2);
                assertSame(best,entry.best);
                assertEquals(weight,entry.weight);
            }
        }
    }
    @Test void equalDistancesAcrossBranchesPreferLowerRunAndExactRadiusIsExcluded() {
        var left=new DanceStage.Show(7);
        var right=new DanceStage.Show(2);
        for (int i=1;i<=10;i++) {
            left.add(new BlockPos(-i,0,0));
            right.add(new BlockPos(i,0,0));
        }
        layout.rebuild(List.of(left,right));
        var center=new Vec3(.5,.5,.5);
        entry.locate(layout,center,2,1);
        assertSame(right,entry.best);
        entry.locate(layout,center,1,1);
        assertNull(entry.best);
        entry.locate(layout,new Vec3(.4,.5,.5),1,1);
        assertSame(left,entry.best);
        assertEquals(.5f,entry.weight,.00001f);
    }
    @Test void cachedStationaryActorStillChecksFeetAndTracksLampRemovalOrRetuning() {
        var show=new DanceStage.Show(12);
        var far=new BlockPos(200,0,0);
        var near=new BlockPos(0,0,0);
        assertTrue(show.add(far));
        assertTrue(show.add(near));
        layout.rebuild(List.of(show));
        var pos=new Vec3(.5,.5,.5);
        entry.locate(layout,pos,64,1);
        assertSame(show,entry.best);
        entry.supportChecked=true;
        entry.locate(layout,pos,64,1);
        assertTrue(entry.supportChecked);
        show.scanned=0;
        assertFalse(show.add(far));
        assertFalse(show.add(near));
        assertFalse(show.finishScan());
        entry.locate(layout,pos,64,2);
        assertFalse(entry.supportChecked);
        assertSame(show,entry.best);
        show.scanned=0;
        assertFalse(show.add(far));
        assertTrue(show.finishScan());
        layout.rebuild(List.of(show));
        entry.locate(layout,pos,64,2);
        assertNull(entry.best);
        var other=new DanceStage.Show(19);
        other.add(near);
        layout.rebuild(List.of(show,other));
        entry.locate(layout,new Vec3(.5,.5,.5),64,3);
        assertSame(other,entry.best);
        layout.rebuild(List.of());
        entry.locate(layout,pos,64,4);
        assertNull(entry.best);
    }
}
