package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlaybackLayoutTest {
    @Test void cardSlidersSwitchesNetworkAndActionsNeverCoverEachOther() {
        // At a 300px GUI height the old fifth row covered the footer.
        for (int gui=240;gui<=480;gui++) {
            int h=Math.min(gui-8,PlaybackLayout.MAX_HEIGHT),y=(gui-h)/2;
            var p=PlaybackLayout.fit(y,h);
            String size="GUI height "+gui;
            assertTrue(p.panelY()>=y+35 && p.panelHeight()>=28,size);
            assertTrue(p.panelY()+p.panelHeight()+2<=p.volumeY()-8,size);
            assertTrue(p.volumeY()+8<p.strengthY()-8,size);
            assertTrue(p.strengthY()+8<p.row(0),size);
            assertTrue(p.rowHeight()>=15 && p.gap()>=2,size);
            for (int i=0;i<4;i++) assertTrue(p.row(i)+p.rowHeight()+2<=p.row(i+1),size);
            assertTrue(p.row(4)+p.rowHeight()+2<=p.networkY()-2,size);
            assertTrue(p.networkY()+12<=p.footerY(),size);
            assertTrue(p.footerY()+21<=y+h-8,size);
        }
    }
}
