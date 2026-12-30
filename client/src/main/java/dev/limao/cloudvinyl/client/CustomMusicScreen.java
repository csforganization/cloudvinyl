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
    private static final String FORMATS="MP3、M4A、FLAC、PCM WAV、Ogg Vorbis";
    private static final AtomicBoolean choosing=new AtomicBoolean();
    private record Draft(String source,String name,String artist) {}
    private final ShopScreen parent;
    private EditBox source,name,artist;
    private Draft other=new Draft("","","");
    private String guessed="",error="",lastInput="";
    private volatile String progress="";
    private boolean direct;
    private ManagementLayout.Import p;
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
        area(ManagementLayout.Import.MAX_WIDTH,ManagementLayout.Import.MAX_HEIGHT);
        p=new ManagementLayout.Import(x,y,w,h);
        Draft draft=source==null?other:draft();
        // Retain the first excess character so an overlong paste fails validation.
        source=field(p.left,p.sourceY,p.sourceWidth(),p.button,
            direct?"粘贴公开音频直链":"拖入音频或粘贴本地路径",draft.source(),direct?AudioRef.MAX_URL+1:4096,true);
        name=field(p.left,p.nameY,p.half,p.button,"必填",draft.name(),160);
        artist=field(p.left+p.half+p.gap,p.nameY,p.span-p.half-p.gap,p.button,"选填",draft.artist(),160);
        name.setResponder(value->{if (error.equals(NAME_REQUIRED) && !Track.clean(value).equals("—")) error="";});
        // EditBox also notifies its responder after some cursor movements.
        lastInput=source.getValue();
        source.setResponder(value->{if (!value.equals(lastInput)) {lastInput=value;reset();}});
        lock(sender!=null);
    }
    private Draft draft() {return new Draft(source.getValue(),name.getValue(),artist.getValue());}
    private void lock(boolean locked) {source.active=name.active=artist.active=!locked;}
    private void reset() {
        generation++;
        error="";progress="";
        if (worker!=null) {worker.interrupt();worker=null;}
        if (audio!=null) {Listening.clearPreview();audio.close();audio=null;}
    }
    private void switchSource(boolean url) {
        if (sender!=null) return;
        if (direct==url) {focus(source,true);return;}
        reset();
        Draft current=draft();
        direct=url;
        source=null;
        rebuildWidgets();
        other=current;
        focus(source,false);
    }
    private void choose(Path path) {
        if (sender!=null || disposed) return;
        switchSource(false);
        source.setValue(path.toString());
        String basename=path.getFileName()==null?"":path.getFileName().toString();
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
        if (ClientPlatform.ANDROID) {switchSource(false);focus(source,true);notice("请粘贴启动器可读取的文件路径");return;}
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
    private void pasteLink() {
        String address=minecraft.keyboardHandler.getClipboard().strip();
        if (address.isBlank() || address.lines().count()!=1) {notice("请复制单个音频直链");focus(source,true);return;}
        // Pasting alone never contacts the remote site.
        source.setValue(address);
        focus(source,false);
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
                    if (name.getValue().isBlank() && !artist.isFocused() && !focusedButton()) focus(name,false);
                });
            } catch (Exception err) {
                String why=Music.error(err);
                if (err instanceof java.io.IOException && !(err instanceof Music.PlaybackError) && !remote)
                    why="文件读取或解码失败，请检查格式、权限和可用空间";
                String message=why;
                minecraft.execute(()->{
                    if (request!=generation || disposed) return;
                    worker=null;progress="";error=message;
                    if (getFocused()==null && !focusedButton()) focus(source,false);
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
        if (doubleClick || sender!=null) return;
        // A temporary blank title while editing must not block pausing an active audition.
        var t=Listening.canSeek() || Listening.buffering()?Listening.current():track();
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
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (sender==null && audio!=null && (containsControl("bar.volume",a,b) || containsControl("mute",a,b))) {
            int steps=wheelSteps("bar.volume",dy);
            if (steps!=0) parent.volume(Preferences.data.previewVolume+.05f*steps);
            return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    @Override public boolean keyPressed(KeyEvent key) {
        if (sender==null && key.hasControlDownWithQuirk()) {
            if (key.key()==GLFW_KEY_L) {focus(source,true);return true;}
            if (key.key()==GLFW_KEY_O) {selectFile();return true;}
            if (key.key()==GLFW_KEY_V && getFocused()==null && !focusedButton()) focus(source,true);
        }
        if (sender==null && key.key()==GLFW_KEY_TAB && !source.getValue().isBlank()) {
            // Put the next useful action after the metadata fields. Keep the source controls
            // reachable at the end of the same cycle, including on reverse navigation.
            String next=audio==null?"inspect":"preview",last=audio!=null?"inspect":direct?"pasteLink":"chooseFile";
            if (key.hasShiftDown()) {
                if (source.isFocused()) {focusButton(last);return true;}
                if (keyboardFocused(next)) {focus(artist,true);return true;}
                if (keyboardFocused("close")) {focusButton("clear");return true;}
            } else {
                if (artist.isFocused()) {focusButton(next);return true;}
                if (keyboardFocused(last)) {focus(source,true);return true;}
                if (keyboardFocused("clear")) {focusButton("close");return true;}
            }
        }
        if (audio!=null && sender==null && key.key()==GLFW_KEY_SPACE && getFocused()==null && !focusedButton()) {
            if (key.hasControlDownWithQuirk()) Listening.stopPreview();else preview();
            return true;
        }
        if ((key.key()==GLFW_KEY_ENTER || key.key()==GLFW_KEY_KP_ENTER) && getFocused() instanceof EditBox) {
            if (sender!=null) return true;
            if (key.hasShiftDown()) focus(artist.isFocused()?name:source,true);
            else if (source.isFocused() && audio==null && worker==null) inspect();
            else if (source.isFocused()) focus(name,true);
            else if (name.isFocused() && !name.getValue().isBlank()) focus(artist,true);
            else if (audio==null && worker==null) inspect();
            else if (audio!=null) preview();
            return true;
        }
        return super.keyPressed(key);
    }
    @Override public void onClose() {
        // Explicit cancellation keeps the inspected file and form for a retry.
        if (sender!=null) {sender.abort("上传已取消，可重新确认");return;}
        minecraft.gui.setScreen(CloudClient.operator?parent:null);
    }
    @Override public void removed() {
        super.removed();
        disposed=true;
        if (sender!=null) sender.abort("上传已取消");
        reset();
    }
    @Override protected void draw() {
        boolean sending=sender!=null, ready=audio!=null, checking=worker!=null;
        boolean updating=ready && CloudClient.catalog.custom.containsKey(audio.ref().id());
        int actions=p.left+p.span-p.action;
        button("fileSource",p.left,p.top,p.tab,p.button,Icon.DOWNLOAD,"本地文件",direct?SAND:TEAL,
            "确认后上传到当前服务器，玩家按需读取",sending?null:()->switchSource(false));
        button("directSource",p.left+p.tab+p.gap,p.top,actions-p.left-p.tab-2*p.gap,p.button,Icon.AUDIO,"音频直链",direct?TEAL:SAND,
            "听众直接从公开音频站点播放",sending?null:()->switchSource(true));
        if (direct) button("pasteLink",actions,p.top,p.action,p.button,Icon.COPY,"粘贴地址",SAND,
            "替换为剪贴板中的地址，点击检测后才会连接",sending?null:this::pasteLink);
        else button("chooseFile",actions,p.top,p.action,p.button,Icon.LISTS,ClientPlatform.ANDROID?"输入路径":"选择文件",SAND,
            ClientPlatform.ANDROID?"粘贴启动器可读取的文件路径":"选择文件并自动检测  Ctrl+O",sending?null:this::selectFile);
        boolean blank=source.getValue().isBlank();
        button("inspect",actions,p.sourceY,p.action,p.button,checking?Icon.STOP:Icon.CHECK,checking?"取消检测":ready?"重新检测":"检测",
            checking?RED:ready?SAND:TEAL,checking?"取消检测，保留表单":blank?"先选择音频来源":"在本机检查整首歌  Enter",sending || blank?null:()->{
                if (doubleClick) return;
                if (checking) reset();else inspect();
            });
        text("歌曲名称 *",p.left+1,p.nameY-12,error.equals(NAME_REQUIRED)?RED:TEXT);
        text("作者 / 艺术家",p.left+p.half+p.gap+1,p.nameY-12,TEXT);
        if (!sending) {
            zone(p.left,p.nameY-13,p.half,13,()->focus(name,true));
            zone(p.left+p.half+p.gap,p.nameY-13,p.half,13,()->focus(artist,true));
        }
        drawInspection(updating);
        button("cancel",p.left,p.footer,p.back,22,sending?Icon.STOP:Icon.BACK,sending?"取消上传":"返回",sending?RED:SAND,
            sending?"取消本次上传，保留已检测的音频和表单":"返回自定义音乐列表",()->{if (!doubleClick) onClose();});
        int cx=p.left+p.back+(p.span-p.back-p.confirm)/2;
        center(direct?"地址会分享给听众":"确认后全服可试听",cx,p.footer+1,TEXT);
        center(direct?"请使用无私密参数的授权链接":"请仅上传有权分享的音频",cx,p.footer+13,FAINT);
        button("publish",p.left+p.span-p.confirm,p.footer,p.confirm,22,Icon.PLUS,sending?"处理中":
            updating?"确认更新":direct?"确认添加":"确认上传",GOLD,
            !ready?"请先完成检测":updating?"更新同一首歌的资料":"加入全服自定义音乐列表",!ready || sending?null:this::publish);
    }
    private void drawInspection(boolean updating) {
        int height=p.cardHeight();
        int pad=p.gap+4,tx=p.left+pad,tw=p.span-2*pad;
        if (audio==null) {
            boolean failed=!error.isEmpty();
            String prompt=failed?error:worker!=null?progress:source.getValue().isBlank()?
                (direct?"检测时会从该地址下载音频":"选取文件后自动检测，确认前不会上传"):"按 Enter 检测，完成后可在本机试听";
            box(p.left,p.card,p.span,height,PAPER);
            box(p.left,p.card,3,height,failed?RED:TEAL);
            int step=Math.clamp((height-18)/3,13,18), first=p.card+height/2-step-4;
            glyph(failed?Icon.ALERT:worker!=null?Icon.CLOCK:Icon.AUDIO,tx,first-2,failed?RED:TEAL);
            fitted(prompt,tx+17,first,tw-17,failed?RED:TEAL);
            fitted("支持 "+FORMATS,tx,first+step,tw,TEXT);
            fitted("上限 128 MiB · 最长 2 小时",tx,first+2*step,tw,FAINT);
            return;
        }
        var ref=audio.ref();
        boolean sending=sender!=null;
        String message=sending?(direct?"正在保存直链…":"正在上传 · "+confirmed*100L/ref.bytes()+"%"):
            !error.isEmpty()?error:Listening.current()!=null?Listening.status():
            updating?"已存在相同音频，确认后更新资料":"检测通过 · 可以试听";
        int color=error.isEmpty() && !Listening.failed()?MINT:CORAL;
        int first=p.statusY();
        box(p.left,p.card,p.span,height,PINE);
        glyph(color==CORAL?Icon.ALERT:sending?Icon.CLOCK:Icon.CHECK,tx,first-2,color);
        fitted(message,tx+17,first,tw-17,color);
        String summary=CustomMedia.size(ref.bytes())+" · "+ref.description();
        fitted(summary,tx,p.formatY(),tw,WHITE);
        int cy=p.playerY();
        if (sending) {
            if (!direct) bar("bar.upload",tx,cy,tw,confirmed/(float)ref.bytes(),GOLD,null,true);
            else fitted("仅保存地址与音频信息",tx,cy-4,tw,SOFT);
        } else drawPlayer(tx,cy,tw);
    }
    private void drawPlayer(int start,int cy,int width) {
        int length=audio.duration();
        long position=scrub<0?Listening.position():(long)(scrub*length);
        String time=Track.time(position)+(width<320?"/":" / ")+Track.time(length);
        int volumeWidth=Math.clamp(width/6,42,86),volumeX=start+width-volumeWidth;
        var icon=Listening.buffering()?Icon.STOP:Listening.playing()?Icon.PAUSE:Listening.failed()?Icon.REPEAT:Icon.PLAY;
        int playW=width<300?22:48,stopX=start+playW+2;
        button("preview",start,cy-10,playW,20,icon,playW<40?"":Listening.control(),TEAL,
            Listening.control()+" · 仅在本机试听  空格",this::preview);
        int progressX=stopX+24,progressWidth=volumeX-30-font.width(time)-p.gap-progressX;
        plain("stop",stopX,cy-10,20,20,Icon.STOP,CORAL,"停止试听  Ctrl+空格",Listening.canStop()?Listening::stopPreview:null);
        boolean seek=Listening.canSeek();
        bar("bar.progress",progressX,cy,progressWidth,18,position/(float)length,MINT,seek?Listening::seek:null,false);
        if (seek) keyboardSlider("bar.progress",d->Listening.seek((Listening.position()+d*5000)/(float)length));
        if (seek && (scrub>=0 || over(progressX,cy-9,progressWidth,18))) {
            float at=scrub>=0?scrub:Math.clamp((mx-progressX)/(float)(progressWidth-1),0f,1f);
            tooltip(Track.time((long)(at*length))+" / "+Track.time(length));
        } else if (!seek) hint(progressX,cy-9,progressWidth,18,"开始试听后可拖动进度");
        right(time,volumeX-30,cy-4,WHITE);
        float volume=Preferences.data.previewVolume;
        plain("mute",volumeX-23,cy-10,20,20,volume==0?Icon.MUTE:Icon.AUDIO,GOLD,volume==0?"恢复试听音量":"静音",parent::mute);
        bar("bar.volume",volumeX,cy,volumeWidth,18,volume,GOLD,parent::volume,true);
        keyboardSlider("bar.volume",d->parent.volume(Preferences.data.previewVolume+d*.05f));
        hint(volumeX,cy-9,volumeWidth,18,"本地试听音量 "+Math.round(100*volume)+"% · 滚轮微调");
    }
}
