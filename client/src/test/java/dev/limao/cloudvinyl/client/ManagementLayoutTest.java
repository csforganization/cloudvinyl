package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ManagementLayoutTest {
    @Test void serverFormFitsAllSevenFieldsAndFullLengthIds() {
        for (int w=312;w<=ManagementLayout.Policy.MAX_WIDTH;w++) {
            int previous=0;
            for (int h=232;h<=ManagementLayout.Policy.MAX_HEIGHT;h++) {
                var p=new ManagementLayout.Policy(13,7,w,h);
                String at=w+"×"+h;
                assertTrue(p.left>=13+9 && p.left+p.col+9<=p.right && p.right+p.col<=13+w-9,at);
                assertTrue((p.col-2*p.gutter)/3>=44 && p.button>=18 && p.top>=7+36,at);
                assertTrue(p.top+2*p.button+6<=p.heading && p.heading+13<=p.first,at);
                assertTrue(p.fieldHeight>=14 && p.fieldWidth>=58 && p.fieldX-p.left>=60,at);
                assertTrue(p.fieldX+p.fieldWidth<=p.left+p.col-p.units,at);
                if (p.step>0) {
                    assertTrue(p.step>=14 && p.minusX()>=p.left+56,at);
                    assertTrue(p.minusX()+p.step<p.fieldX && p.plusX()>=p.fieldX+p.fieldWidth+2,at);
                    assertTrue(p.plusX()+p.step<=p.left+p.col-p.units,at);
                }
                for (int i=0;i<7;i++) {
                    assertTrue(p.row(i)<=p.fieldY(i) && p.fieldY(i)+p.fieldHeight<=p.row(i+1),at);
                }
                int digits=19*6,clear=Math.clamp(p.idHeight(digits)-2,16,22);
                assertTrue(p.idWidth()-10-clear>=digits+2,at);
                assertTrue(p.idWidth()+p.locateWidth<=p.col && p.first+p.button+p.gap<=p.actionY,at);
                assertTrue(p.actionY+p.actionHeight+p.gap<=p.tabY && p.tabY+p.actionHeight+p.gap<=p.listY,at);
                assertTrue(p.rows>=previous && p.rows>=3 && p.rowHeight>=16,at);
                assertTrue(p.listY+p.rows*p.rowHeight+p.gap<=p.bottom && p.row(7)+p.gap<=p.bottom,at);
                assertTrue(p.bottom+p.button<=7+h-8,at);
                previous=p.rows;
            }
        }
    }

    @Test void localPlayerStaysBetweenMetadataAndPublication() {
        for (int w=312;w<=ManagementLayout.Import.MAX_WIDTH;w++) {
            var p=new ManagementLayout.Import(11,17,w,ManagementLayout.Import.MAX_HEIGHT);
            String at="width "+w;
            assertEquals(p.span,p.sourceWidth()+p.gap+p.action,at);
            assertTrue(p.sourceWidth()>=213 && p.action>=68 && p.button>=20,at);
            assertTrue(p.tab>=90 && 2*p.tab+p.gap<=p.sourceWidth(),at);
            assertTrue(p.left>=11+10 && p.left+p.span<=11+w-10 && p.top>=17+39,at);
            assertTrue(p.top+p.button+p.gap<=p.sourceY && p.sourceY+p.button+18<=p.nameY,at);
            assertTrue(p.nameY+p.button+p.gap<=p.card && p.cardHeight()>=50,at);
            assertTrue(p.card+4<=p.statusY() && p.statusY()+13<=p.formatY(),at);
            assertTrue(p.formatY()+10<=p.playerY()-10 && p.playerY()+10<=p.footer-p.gap,at);
            assertTrue(p.span-p.confirm-p.back>=150 && p.footer+22<=17+ManagementLayout.Import.MAX_HEIGHT-10,at);
        }
    }

    @Test void fullHdAtThreeTimesScaleLeavesRoomAroundBothFormsAndFitsFiveSongs() {
        var p=new ManagementLayout.Policy(0,0,ManagementLayout.Policy.MAX_WIDTH,ManagementLayout.Policy.MAX_HEIGHT);
        assertTrue(ManagementLayout.Policy.MAX_WIDTH<=494 && ManagementLayout.Policy.MAX_HEIGHT<=324);
        assertTrue(ManagementLayout.Import.MAX_WIDTH<=434 && ManagementLayout.Import.MAX_HEIGHT<=284);
        assertTrue(p.rows>=5 && p.rowHeight>=18 && p.step>=16 && p.locateWidth>=38);
    }
}
