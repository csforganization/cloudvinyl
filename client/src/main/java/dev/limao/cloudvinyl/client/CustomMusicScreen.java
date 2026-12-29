package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.music.*;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.lwjgl.glfw.GLFW.*;

/** Separate source selection and local audition from explicit operator publication. */
final class CustomMusicScreen extends PixelScreen {
    private static final String NAME_REQUIRED="请为这首歌曲命名";
    private static final AtomicBoolean choosing=new AtomicBoolean();
    private final ShopScreen parent;
    private EditBox source,name,artist;
    private String file="",link="",guessed="",error="";
    private volatile String progress="";
    private boolean direct;
    private int a,span,row,step,buttonH,chooser;
    private volatile int generation;
    private Thread worker;
    private CustomMedia.Tested audio;
    private AudioClient.Sender sender;
    private int confirmed;
    private boolean disposed;

    CustomMusicScreen(ShopScreen parent) {
        super("添加自定义音乐");
        this.parent=parent;
        Listening.clearPreview();
    }
    @Override protected void init() {
        area(434,284);
        int pad=w<350?10:15;
        a=x+pad;span=w-pad*2;row=y+39;step=(h-72)/6;
        buttonH=Math.min(21,step-4);
        chooser=direct?0:w<350?55:78;
        int half=(span-6)/2;
        String input=source==null?(direct?link:file):source.getValue();
        source=field(a,row+step,span-chooser,buttonH,direct?"https://…  公开音频直链":"拖入文件或粘贴本地路径",input,2048);
        name=field(a,row+step*2+8,half,buttonH,"必填",name==null?"":name.getValue(),160);
        artist=field(a+half+6,row+step*2+8,span-half-6,buttonH,"选填",artist==null?"":artist.getValue(),160);
        name.setResponder(value->{if (error.equals(NAME_REQUIRED) && !value.isBlank()) error="";});
        source.setResponder(value->{
            if (direct) link=value;else file=value;
            reset();
        });
        lock(sender!=null);
    }
    private void lock(boolean locked) {source.active=name.active=artist.active=!locked;}
    private void reset() {
        generation++;
        error="";progress="";
        if (worker!=null) {worker.interrupt();worker=null;}
        if (audio!=null) {Listening.clearPreview();audio.close();audio=null;}
    }
    private void switchSource(boolean url) {
        if (direct==url || sender!=null) return;
        reset();
        direct=url;
        source=null;
        rebuildWidgets();
        focus(source,false);
    }
    private void choose(Path path) {
        if (sender!=null || disposed) return;
        switchSource(false);
        source.setValue(path.toString());
        String basename=path.getFileName().toString();
        int dot=basename.lastIndexOf('.');
        if (name.getValue().isBlank() || name.getValue().equals(guessed)) {
            guessed=dot>0?basename.substring(0,dot):basename;
            name.setValue(guessed);
        }
        inspect();
    }
    @Override public void onFilesDrop(List<Path> paths) {
        if (paths.size()!=1) {notice("每次请选择一个音频文件");return;}
        choose(paths.getFirst());
    }
    private void selectFile() {
        if (ClientPlatform.ANDROID) {focus(source,true);notice("请粘贴启动器可读取的文件路径");return;}
        if (!choosing.compareAndSet(false,true)) {notice("文件选择器已打开");return;}
        int request=generation;
        Thread.ofVirtual().name("cloudvinyl-file-dialog").start(()->{
            try {
                String path=org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                    "CloudVinyl - Select audio","",null,null,false);
                if (path==null || path.isBlank()) return;
                var selected=Path.of(path);
                minecraft.execute(()->{if (request==generation && !disposed) choose(selected);});
            } catch (RuntimeException | LinkageError err) {
                minecraft.execute(()->{if (!disposed) notice("无法启动选择器，请拖入文件或粘贴路径");});
            } finally {choosing.set(false);}
        });
    }
    private void inspect() {
        if (sender!=null) return;
        reset();
        String input=source.getValue().strip();
        if (input.isEmpty()) {error=direct?"请先粘贴音频直链":"请选择本地音频文件";focus(source,false);return;}
        progress=direct?"正在连接音频站点…":"正在读取文件…";
        int request=generation;
        boolean remote=direct;
        worker=Thread.ofVirtual().name("cloudvinyl-inspect").start(()->{
            try {
                var checked=CustomMedia.inspect(remote,input,s->{if (generation==request) progress=s;});
                minecraft.execute(()->{
                    if (request!=generation || disposed) {checked.close();return;}
                    worker=null;progress="";audio=checked;
                    if (name.getValue().isBlank()) focus(name,false);
                });
            } catch (Exception err) {
                String why=Music.error(err);
                if (err instanceof java.io.IOException && !(err instanceof Music.PlaybackError) && !remote)
                    why="文件读取或解码失败，请检查格式、权限和可用空间";
                String message=why;
                minecraft.execute(()->{
                    if (request!=generation || disposed) return;
                    worker=null;progress="";error=message;
                });
            }
        });
    }
    private Track track() {
        if (audio==null) return null;
        try {return audio.track(name.getValue(),artist.getValue());}
        catch (IllegalArgumentException err) {focus(name,true);error=NAME_REQUIRED;return null;}
    }
    private void preview() {
        var t=track();
        if (t==null) return;
        error="";
        Listening.toggle(new Music.Entry(t,"",Music.Access.FULL));
    }
    private void publish() {
        if (sender!=null || doubleClick) return;
        var t=track();
        if (t==null) return;
        Listening.clearPreview();
        error="";confirmed=0;
        lock(true);
        var sending=sender=new AudioClient.Sender(audio,bytes->confirmed=bytes);
        sender.finished.whenCompleteAsync((result,err)->{
            if (sender!=sending || disposed) return;
            sender=null;lock(false);
            if (err!=null) {error=Music.error(err);return;}
            onClose();
            parent.published(t);
        },minecraft);
        sending.start(t);
    }
    @Override public boolean keyPressed(KeyEvent key) {
        if ((key.key()==GLFW_KEY_ENTER || key.key()==GLFW_KEY_KP_ENTER) && getFocused() instanceof EditBox) {
            if (audio==null && worker==null) inspect();
            else if (audio!=null && sender==null) preview();
            return true;
        }
        return super.keyPressed(key);
    }
    @Override public void onClose() {minecraft.gui.setScreen(CloudClient.operator?parent:null);}
    @Override public void removed() {
        super.removed();
        disposed=true;
        if (sender!=null) sender.abort("上传已取消");
        reset();
    }
    @Override protected void draw() {
        int half=(span-6)/2,bar=row+3*step+6,foot=y+h-30;
        boolean sending=sender!=null;
        button("fileSource",a,row,half,buttonH,Icon.DOWNLOAD,"上传文件",direct?SAND:TEAL,
            "在本机完成检测后，上传到当前服务器",sending?null:()->switchSource(false));
        button("directSource",a+half+6,row,span-half-6,buttonH,Icon.AUDIO,"添加直链",direct?TEAL:SAND,
            "听众直接从公开音频站点播放",sending?null:()->switchSource(true));
        if (!direct) button("chooseFile",a+span-chooser+4,row+step,chooser-4,buttonH,Icon.LISTS,"选择文件",SAND,
            "也可把本地文件拖到面板中",sending?null:this::selectFile);
        text("歌曲名称 *",a+1,row+step*2-3,TEXT);
        text("作者 / 艺术家",a+half+7,row+step*2-3,TEXT);
        int infoH=step*2-9;
        box(a,bar,span,infoH,audio==null?PAPER:PINE);
        if (audio!=null) {
            var ref=audio.ref();
            String summary=Track.time(audio.duration())+" · "+CustomMedia.size(ref.bytes())+" · "+ref.description();
            String line=sending?(direct?"正在保存直链…":"正在上传 · "+confirmed*100L/ref.bytes()+"%"):
                !error.isEmpty()?error:Listening.current()!=null?Listening.status():
                CloudClient.catalog.custom.containsKey(ref.id())?"已存在相同音频，确认后更新名称与作者":"检测通过 · 可以试听";
            fitted(line,a+8,bar+(infoH-20)/2,span-16,error.isEmpty() && !Listening.failed()?MINT:CORAL);
            fitted(summary,a+8,bar+(infoH-20)/2+12,span-16,WHITE);
            if (sending) box(a,bar+infoH-2,(int)(span*(long)confirmed/ref.bytes()),2,GOLD);
        } else {
            String line=!error.isEmpty()?error:worker!=null?progress:"支持 MP3、M4A、FLAC、PCM WAV、Ogg Vorbis";
            fitted(line,a+8,bar+(infoH-20)/2,span-16,error.isEmpty()?TEAL:RED);
            fitted("文件上限 128 MiB · 时长上限 2 小时",a+8,bar+(infoH-20)/2+12,span-16,FAINT);
        }
        fitted(direct?"直链会分享给听众，请使用有授权、不含私密参数的长期链接。":
            "确认后才会上传音频，所有玩家均可试听。请仅上传有权分享的文件。",a,bar+infoH+6,span,FAINT);
        int back=span/5,mid=(span-back-12)/3,place=a+back+4;
        button("cancel",a,foot,back,20,Icon.BACK,sending?"取消":"返回",SAND,"返回自定义音乐列表",this::onClose);
        button("inspect",place,foot,mid,20,worker==null?Icon.CHECK:Icon.STOP,worker!=null?"取消检测":audio==null?"检测":"重新检测",
            SAND,"在本机检查整首歌，无需上传",sending?null:worker!=null?this::reset:this::inspect);
        button("preview",place+mid+4,foot,mid,20,Listening.playing()?Icon.PAUSE:Icon.PLAY,
            Listening.current()!=null?Listening.control():"试听",TEAL,"仅在本机播放已检测的音频",audio==null || sending?null:this::preview);
        int last=place+mid*2+8;
        button("publish",last,foot,a+span-last,20,Icon.PLUS,sending?"处理中":audio!=null &&
            CloudClient.catalog.custom.containsKey(audio.ref().id())?"确认更新":direct?"确认添加":"确认上传",GOLD,
            "加入全服自定义音乐列表",audio==null || sending?null:this::publish);
    }
}
