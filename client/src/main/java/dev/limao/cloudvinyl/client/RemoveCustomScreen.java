package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Track;

/** Unlisting is deliberately separate from withdrawing rewards and deleting media. */
final class RemoveCustomScreen extends PixelScreen {
    private final ShopScreen parent;
    private final Track song;
    RemoveCustomScreen(ShopScreen parent,Track song) {
        super("移出自定义音乐");this.parent=parent;this.song=song;
    }
    @Override protected void init() {area(344,168);}
    @Override public void onClose() {minecraft.gui.setScreen(CloudClient.operator?parent:null);}
    @Override protected void draw() {
        int a=x+12,span=w-24;
        box(a,y+39,span,38,PINE);
        glyph(Icon.DISC,a+7,y+45,GOLD);
        fitted(song.title()+"  ·  "+song.artist(),a+24,y+47,span-32,WHITE);
        fitted(song.sourceLabel()+"  ·  "+Track.time(song.durationMs())+"  ·  #"+song.id(),a+8,y+62,span-16,SOFT);
        glyph(Icon.ALERT,a,y+84,RED);
        fitted("移出后，玩家将无法再刻录这首歌。",a+17,y+86,span-17,RED);
        fitted("已有唱片仍可播放，服务器保留原音源。",a+1,y+102,span-2,TEXT);
        fitted("典藏列表和自然曲库中的条目也会保留。",a+1,y+116,span-2,FAINT);
        int half=(span-6)/2,foot=y+h-33;
        button("cancel",a,foot,half,22,Icon.BACK,"取消",SAND,"保留此曲目并返回  Esc",this::onClose);
        button("confirm",a+half+6,foot,span-half-6,22,Icon.DELETE,"确认移出",RED,"仅从自定义音乐列表中移出",()->{
            if (doubleClick) return;
            if (!song.equals(CloudClient.catalog.custom.get(song.id()))) {onClose();parent.notice("曲目已更新，请重新确认");return;}
            onClose();
            parent.removeCustom(song);
        });
    }
}
