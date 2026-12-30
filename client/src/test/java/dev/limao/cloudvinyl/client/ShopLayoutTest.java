package dev.limao.cloudvinyl.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ShopLayoutTest {
    @Test void searchRowsAndActionsFitBetweenHeaderAndTransportAtEveryHeight() {
        int previous=0;
        for (int height=232;height<=ShopLayout.MAX_HEIGHT;height++) {
            int top=4+32;
            var p=ShopLayout.fit(4,4,632,height);
            String size="height "+height;
            assertTrue(p.searchY()>=top+4 && p.searchHeight()>=20,size);
            assertTrue(p.toolsY()>=p.searchY()+p.searchHeight()+3,size);
            assertTrue(p.listY()>=p.toolsY()+p.toolsHeight()+3,size);
            assertTrue(p.rows()>=previous && p.rows()>=4 && p.row()>=24 && p.row()<=33,size);
            assertTrue(p.listY()+p.rows()*p.row()<=p.foot()-4,size);
            previous=p.rows();
            var d=p.detail();
            assertTrue(d.side()>=22 && d.artY()>=top+3,size);
            assertTrue(d.titleY()>=d.artY()+d.side()+3,size);
            assertTrue(d.accessY()>=d.titleY()+(d.showId()?3:2)*d.line()+3,size);
            assertTrue(d.actions()>=d.accessY()+14 && d.button()>=19 && d.button()<=22 && d.gap()>=3,size);
            assertTrue(d.actions()+3*d.step()+d.button()<=p.foot()-4,size);
            var player=p.player();
            assertTrue(player.buttonY()>p.foot() && player.buttonY()+player.buttonHeight()<height,size);
            assertTrue(player.labelY()-4>p.foot() && player.labelY()+12<=player.barY()-8,size);
            assertTrue(player.barY()+8<height,size);
        }
    }

    @Test void transportAndThreeColumnsRemainUsableAtEveryWidth() {
        for (int width=312;width<=ShopLayout.MAX_WIDTH;width++) {
            var p=ShopLayout.fit(4,4,width,352);
            String size="width "+width;
            assertTrue(p.left()>=57 && p.right()-2*p.inset()>=94,size);
            assertTrue(width-8-p.left()-p.right()-2*p.inset()>=133,size);
            assertTrue(p.detail().side()+22<p.right(),size);
            var t=p.player();
            assertTrue(t.start()>=8 && t.key()>=18 && t.playWidth()>=42,size);
            assertTrue(t.start()+t.key()<t.play() && t.play()+t.playWidth()<t.next(),size);
            assertTrue(t.next()+t.key()<t.stop() && t.stop()+t.key()<t.progress(),size);
            assertTrue(t.end()-t.progress()>=110 && t.end()<t.queue(),size);
            assertTrue(t.queue()+t.queueWidth()<=t.volume()-4 && t.volumeWidth()>=44,size);
            assertTrue(t.volume()+t.volumeWidth()<=width-4,size);
        }
    }

    @Test void commonScalesBalanceTargetSizeAndResultCount() {
        var small=at(320,240);
        assertEquals(4,small.rows());
        assertTrue(small.row()>=26);
        assertEquals(5,at(455,256).rows());
        assertEquals(5,at(456,256).rows());
        assertEquals(6,at(427,300).rows());
        assertEquals(6,at(427,320).rows());
        assertEquals(576,ShopLayout.panelWidth(640));
        assertEquals(320,ShopLayout.panelHeight(640,360));
        var fullHD=at(640,360);
        assertEquals(7,fullHD.rows());
        assertTrue(fullHD.row()>=26 && fullHD.detail().button()>=20);
        assertEquals(7,at(640,480).rows());
        assertEquals(8,at(854,480).rows());
        assertEquals(8,at(960,540).rows());
    }
    private static ShopLayout at(int width,int height) {
        int w=ShopLayout.panelWidth(width),h=ShopLayout.panelHeight(width,height);
        assertTrue(w<=width-8 && h<=height-8);
        return ShopLayout.fit((width-w)/2,(height-h)/2,w,h);
    }
}
