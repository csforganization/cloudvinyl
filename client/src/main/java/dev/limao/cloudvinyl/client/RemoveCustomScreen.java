package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.Track;

/** Unlisting is deliberately separate from withdrawing rewards and deleting media. */
final class RemoveCustomScreen extends PixelScreen {
    private final ShopScreen parent;
    private final Track song;
    RemoveCustomScreen(ShopScreen parent,Track song) {
        super("移出自定义音乐");this.parent=parent;this.song=song;
    }
    @Override protected void init() {area(354,163);}
    @Override public void onClose() {minecraft.gui.setScreen(CloudClient.operator?parent:null);}
    @Override protected void draw() {
        int a=x+15,span=w-30;
        fitted("「"+song.title()+"」 · "+song.artist(),a,y+47,span,TEAL);
        text("移出后，玩家将无法再刻录这首歌。",a,y+70,TEXT);
        text("已发唱片、典藏列表与自然曲库仍保留。",a,y+86,TEXT);
        text("服务器保留原音源，已有唱片可继续播放。",a,y+102,FAINT);
        button("cancel",a,y+h-35,span/2-3,21,Icon.BACK,"取消",SAND,"",this::onClose);
        button("confirm",a+span/2+3,y+h-35,span/2-3,21,Icon.DELETE,"确认移出",RED,"",()->{
            if (!song.equals(CloudClient.catalog.custom.get(song.id()))) {onClose();parent.notice("曲目已更新，请重新确认");return;}
            onClose();
            parent.removeCustom(song);
        });
    }
}
