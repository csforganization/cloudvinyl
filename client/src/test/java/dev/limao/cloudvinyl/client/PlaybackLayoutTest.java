package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackLayoutTest {
    @Test void fourPairedRowsStayInsideTheCompactSettingsDialog() {
        for (int gui=240;gui<=480;gui++) {
            int h=PlaybackLayout.heightFor(gui),y=(gui-h)/2;
            var p=PlaybackLayout.fit(y,h);
            String size="GUI height "+gui;
            assertTrue(y>=4 && h<=268,size);
            assertTrue(p.panelY()>=y+35 && p.panelHeight()>=28,size);
            assertTrue(p.panelY()+p.panelHeight()<=p.labelY()-p.target()/2,size);
            assertTrue(p.labelY()+(p.target()+1)/2<=p.sliderY()-p.target()/2,size);
            assertTrue(p.sliderY()+p.target()/2<p.row(0),size);
            assertTrue(p.rowHeight()>=18 && p.rowHeight()<=24 && p.gap()>=2,size);
            for (int i=0;i<3;i++) assertTrue(p.row(i)+p.rowHeight()+2<=p.row(i+1),size);
            assertTrue(p.row(3)+p.rowHeight()+4<=p.infoY(),size);
            assertTrue(p.infoY()+12<=p.footerY(),size);
            assertTrue(p.footerY()+p.footerHeight()<=y+h-7,size);
        }
        assertEquals(432,PlaybackLayout.widthFor(640));
        assertEquals(268,PlaybackLayout.heightFor(360));
        assertEquals(PlaybackLayout.widthFor(640),PlaybackLayout.widthFor(854));
        assertEquals(PlaybackLayout.heightFor(360),PlaybackLayout.heightFor(480));
    }
    @Test void acousticPresetStripAndEightCardsFitEveryScaledScreen() {
        for (int h=232;h<=PlaybackLayout.MAX_HEIGHT;h++) for (int w=312;w<=PlaybackLayout.MAX_WIDTH;w++) {
            var p=PlaybackLayout.fit(4,h);
            var a=new AcousticLayout(p,4,w);
            assertEquals(a.left(),a.presetLeft(0));
            assertEquals(a.end(),a.presetLeft(6)+a.presetWidth(6));
            for (int i=0;i<7;i++) assertTrue(a.presetWidth(i)>=34);
            assertTrue(a.sectionY()>=a.presetY()+a.presetHeight()+2);
            assertTrue(a.firstRow()>=a.sectionY()+a.sectionHeight()+2);
            assertEquals(a.left(),a.sectionLeft(0));
            assertEquals(a.end(),a.sectionLeft(3)+a.sectionWidth(3));
            for (int i=0;i<4;i++) assertTrue(a.sectionWidth(i)>=70);
            assertTrue(a.stepSize()>=12);
            assertTrue(a.row(3)+a.rowHeight()+3<=p.infoY());
            assertTrue(a.column(1)-a.column(0)-a.cardWidth()>=6);
            assertTrue(a.cardWidth()-2*(a.stepSize()+5+a.inset())>=75);
            for (int r=0;r<4;r++) {
                assertTrue(a.labelY(r)-a.row(r)>=6);
                assertTrue(a.labelY(r)+a.stepSize()/2<=a.barY(r)-a.stepSize()/2);
                assertTrue(a.barY(r)+(a.stepSize()+1)/2<=a.row(r)+a.rowHeight());
            }
        }
    }
}
