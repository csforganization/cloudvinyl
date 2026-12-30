package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkshopLayoutTest {
    // Offset the panel to catch accidental mixing of screen and panel coordinates.
    private static WorkshopLayout fit(WorkshopLayout.Size size,int width,int height) {
        assertTrue(size.width()<=width-8 && size.height()<=height-8);
        var p=WorkshopLayout.fit(11,7,size.width(),size.height());
        assertTrue(p.left()>=20 && p.end()<=11+size.width()-9 && p.top()>=7+37);
        assertTrue(p.actionHeight()>=20 && p.footer()+p.actionHeight()<=7+size.height()-9);
        return p;
    }

    @Test void workbenchPaletteAndToolbarStaySeparateAcrossGuiScales() {
        for (int w=320;w<=550;w++) for (int h=240;h<=330;h++) {
            var p=fit(WorkshopLayout.recipeSize(w,h),w,h);
            var r=p.recipe();
            String at=w+"×"+h;
            assertTrue(r.cell()>=23 && r.cell()<=32 && r.gx()>=p.left(),at);
            assertTrue(r.gx()+3*r.cell()+12+p.gap()+r.product()<=p.left()+r.span(),at);
            assertTrue(p.left()+r.span()+10<=r.materials() && r.materials()+r.side()==p.end(),at);
            assertTrue(r.state()+r.toggleHeight()+p.gap()<=r.gy(),at);
            assertTrue(r.gy()+3*r.cell()+p.gap()<=r.brush(),at);
            assertTrue(r.brush()+p.actionHeight()+p.gap()<=r.help(),at);
            assertTrue(r.help()+(r.shortcuts()?3:2)*r.lineHeight()+p.gap()<=p.footer(),at);
            assertTrue(r.tile()>=19 && r.cols()>=9 && r.rows()>=6,at);
            assertTrue(r.gridX()>=r.materials() && r.gridX()+r.cols()*r.tile()<=p.end(),at);
            assertTrue(r.gridY()>=p.top()+p.actionHeight()+p.gap(),at);
            assertTrue(r.gridY()+r.rows()*r.tile()+p.gap()<=r.paging(),at);
            assertTrue(r.paging()+p.actionHeight()+p.gap()<=p.footer(),at);
            assertTrue(r.samples()>=2 && r.samples()<=9,at);
            assertTrue(26+r.samples()*r.tile()+p.gap()+r.pageWidth()<=r.side(),at);
            assertTrue(r.pageWidth()>=2*p.actionHeight()+45,at);
        }
    }

    @Test void tuningInventoryAndTrayLeaveRoomForTheStatusAndActions() {
        for (int w=320;w<=500;w++) for (int h=240;h<=320;h++) {
            var p=fit(WorkshopLayout.tunerSize(w,h),w,h);
            var t=p.tuner();
            String at=w+"×"+h;
            assertTrue(t.cell()>=16 && t.cell()<=24 && t.left()>=p.left(),at);
            assertTrue(t.left()+t.cell()*9+10<=t.right() && t.right()+t.cell()*8<=p.end(),at);
            assertTrue(p.top()+t.heading()+4<=t.caption() && t.caption()+14<=t.grid(),at);
            assertTrue(t.grid()+t.cell()*4+p.gap()<=t.info(),at);
            assertTrue(t.infoHeight()>=35 && t.infoHeight()<=40 && t.info()+t.infoHeight()+p.gap()<=p.footer(),at);
        }
    }

    @Test void equipmentIncludesBothHeadingsAndAlignedSteppersAtEverySize() {
        for (int w=320;w<=410;w++) for (int h=240;h<=290;h++) {
            var p=fit(WorkshopLayout.equipmentSize(w,h),w,h);
            var r=p.equipment();
            String at=w+"×"+h;
            assertEquals(p.span(),2*r.column()+r.gap());
            assertTrue(r.column()>=140 && r.height()>=19 && r.heading()>=12,at);
            assertTrue(r.numberWidth()>=36 && r.numberX(p.left())-r.step()>=p.left()+52,at);
            assertEquals(p.left()+r.column(),r.numberX(p.left())+r.numberWidth()+r.step(),at);
            int end=p.top();
            for (int row=0;row<8;row++) {
                assertTrue(end<=r.row(row),at+" row "+row);
                end=r.row(row)+(row%4==0?r.heading():r.height())+3;
            }
            assertTrue(end<=p.footer(),at);
        }
    }

    @Test void threeTimesGuiKeepsUsefulMaterialDensityAndDoesNotStretchShortForms() {
        for (int[] sizes:new int[][]{{320,240,54},{455,256,84},{456,256,84},{640,360,153},{854,480,153}}) {
            int w=sizes[0],h=sizes[1];
            var equipment=WorkshopLayout.equipmentSize(w,h);
            var tuner=WorkshopLayout.tunerSize(w,h);
            var recipe=WorkshopLayout.recipeSize(w,h);
            var palette=fit(recipe,w,h).recipe();
            assertTrue(palette.cols()*palette.rows()>=sizes[2],w+"×"+h);
            assertTrue(equipment.width()<=404 && equipment.height()<298);
            assertTrue(tuner.width()<=464 && tuner.height()<=266);
            assertTrue(recipe.width()<=516 && recipe.height()<=311);
            if (w>=455) assertTrue(recipe.width()<=w-24 && recipe.height()<=h-16);
        }
    }
}
