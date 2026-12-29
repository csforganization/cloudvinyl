package dev.limao.cloudvinyl.client;

import dev.limao.cloudvinyl.*;
import dev.limao.cloudvinyl.music.*;
import dev.limao.cloudvinyl.music.Music.*;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import static org.lwjgl.glfw.GLFW.*;

/** One browser for the engraver and the permission-checked operator panel. */
public final class ShopScreen extends PixelScreen {
    public enum Page {
        HOT("热歌榜",3778678,Icon.HOT), NEW("新歌榜",3779629,Icon.NEW), RISING("飙升榜",19723756,Icon.RISE),
        PLAYLISTS("推荐歌单",0,Icon.LISTS), CUSTOM("自定义音乐",0,Icon.DISC), FAVORITES("我的收藏",0,Icon.LIKED), RECENT("播放历史",0,Icon.CLOCK),
        COLLECTION("典藏列表",0,Icon.STAR), NATURAL("自然曲库",0,Icon.LEAF),
        QUERY("搜索结果",0,Icon.FIND), QUEUE("试听队列",0,Icon.QUEUE);
        final String label;
        final long id;
        final Icon icon;
        Page(String label,long id,Icon icon) { this.label=label;this.id=id;this.icon=icon; }
    }
    private record View(Page page,List<Entry> sourceSongs,List<Playlist> lists,Entry selected,
            String heading,String query,String input,String placeholder,int first,int cursor,Supplier<List<Entry>> loader) {}
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.systemDefault());
    private final boolean admin;
    private final Screen parent;
    private final PersonalLibrary library=CloudClient.library();
    private final PreviewQueue queue=new PreviewQueue();
    private final Deque<View> history=new ArrayDeque<>();
    private final Map<Page,View> tabs=new EnumMap<>(Page.class);
    private View origin;
    private int customFilter;
    private long token,libraryVersion;
    private Wire.BenchInfo machine;
    private long unbindUntil,machineAt;
    private EditBox search;
    private List<Entry> sourceSongs=List.of(), songs=List.of();
    private List<Playlist> playlists=List.of();
    private Entry selected;
    private Page page;
    private Supplier<List<Entry>> loader;
    private int start,rows,serial,detailSerial,left,right,mid,listWidth,top,foot,row,listY,cursor;
    private String heading="",placeholder="",detailError="",pendingTitle="",pendingQuery="",lastWarning="";
    private boolean narrow,compact,loading,loadError,checking;
    private long removeUntil,filterAt,lastToggle,lastAction,confirmUntil,lookupAt;
    private float lastVolume=.65f;
    private Entry menuSong;
    private boolean filterOpen, cachedCoversOnly;
    private int menuX,menuY;

    public ShopScreen(boolean admin,long token) {this(admin,token,null);}
    ShopScreen(boolean admin,long token,Screen parent) {
        super(admin?"OP 管理面板":"唱片刻录机");
        this.admin=admin;this.token=token;this.parent=parent;
        Listening.clearPreview();
    }
    @Override protected void init() {
        area(604,370);
        narrow=w<448;compact=h<296;
        left=narrow?55:Math.clamp(w/6,79,99);
        right=narrow?Math.min(128,w/3):Math.clamp(w*28/100,134,169);
        mid=x+4+left; listWidth=w-left-right-8;
        top=y+32; foot=y+h-(compact?43:51);
        listY=top+(compact?45:54);
        rows=Math.max(1,(foot-listY-4)/(compact?23:30));
        row=Math.min(34,(foot-listY-4)/rows);
        String value=search==null?"":search.getValue();
        int gap=narrow?5:8;
        int sx=mid+gap, sw=listWidth-2*gap-searchButtonWidth()-4;
        search=field(sx,top+(compact?4:7),sw,compact?18:21,"",value,480,true);
        search.setResponder(q->{if (localPage()) filterAt=now()+165;});
        menuSong=null;filterOpen=false;
        if (page==null) show(Page.HOT);
        else if (localPage()) refreshLocal();
        else project();
        searchHint();clampScroll();
    }
    private boolean localPage() {
        return page==Page.CUSTOM || page==Page.NATURAL || page==Page.COLLECTION || page==Page.FAVORITES || page==Page.RECENT || page==Page.QUEUE;
    }
    private int searchButtonWidth() {return narrow?25:57;}
    boolean requiresOperator() {return admin;}
    private void searchHint() {
        String caption=localPage()?(narrow?"筛选歌曲":"筛选歌名、歌手或 ID"):
            narrow?"歌名 / ID":"搜索歌名、歌手、ID 或网易云链接";
        search.setMessage(net.minecraft.network.chat.Component.literal(caption));
    }
    private void clampScroll() {start=Math.clamp(start,0,Math.max(0,size()-rows));}
    private int size() {return page==Page.PLAYLISTS?playlists.size():songs.size();}
    private void reveal(int i) {
        if (i<start) start=i;
        if (i>=start+rows) start=i-rows+1;
        clampScroll();
    }
    private View snapshot() {
        String input=localPage()?search.getValue():page==Page.QUERY && heading.equals(Page.QUERY.label)?pendingQuery:"";
        return new View(page,sourceSongs,playlists,selected,heading,pendingQuery,input,placeholder,start,cursor,loader);
    }
    private void saveTab() {
        if (page!=null && page!=Page.QUERY && page!=Page.QUEUE && !loading && !loadError)
            tabs.put(page,snapshot());
    }
    private void restore(View old) {
        resetResults();
        page=old.page;heading=old.heading;pendingQuery=old.query;
        search.setValue(old.input);searchHint();
        sourceSongs=old.sourceSongs;playlists=old.lists;start=old.first;cursor=old.cursor;loader=old.loader;
        loading=false;placeholder=old.placeholder;
        if (localPage()) {
            selected=old.selected;refreshLocal();
            if (selected!=null && selected==old.selected) choose(selected);
        }
        else {
            project();
            int i=old.selected==null?-1:indexOf(old.selected.track().id());
            if (i>=0) choose(songs.get(i));
        }
        clampScroll();
    }
    public void show(Page next) {
        if (next==Page.QUERY || !admin && (next==Page.NATURAL || next==Page.COLLECTION)) return;
        if (next==page) {
            if (loadError) refresh();
            else if (localPage()) refreshLocal();
            return;
        }
        saveTab();
        history.clear();
        var saved=tabs.get(next);
        if (saved!=null) {restore(saved);return;}
        loadTab(next);
    }
    private void loadTab(Page next) {
        resetResults();
        page=next;heading=page.label;searchHint();
        search.setValue("");filterAt=0;
        if (localPage()) {refreshLocal();return;}
        if (page==Page.PLAYLISTS) {
            int batch=serial;
            Music.async(()->Music.source.featured()).whenCompleteAsync((list,err)->{
                if (batch!=serial) return;
                loading=false;
                if (err!=null) {loadError=true;placeholder=Music.error(err);return;}
                playlists=list;placeholder="暂无公开歌单";
            },minecraft);
        } else if (next.id!=0) fetch(()->Music.source.playlist(next.id));
    }
    private static boolean matches(Track t,String q) {
        return q.isEmpty() || (t.title()+" "+t.artist()+" "+t.id()).toLowerCase(Locale.ROOT).contains(q);
    }
    private void refreshLocal() {
        filterAt=0;loading=loadError=false;libraryVersion=library.revision();
        String q=search.getValue().strip().toLowerCase(Locale.ROOT);
        long old=selected==null?0:selected.track().id();
        if (page==Page.QUEUE) {
            sourceSongs=queue.entries().stream().filter(e->matches(e.track(),q)).toList();
        } else {
            Collection<Track> tracks=switch(page) {
                case FAVORITES -> library.favorites();
                case RECENT -> library.recent();
                case CUSTOM -> CloudClient.catalog.custom.values();
                case NATURAL -> CloudClient.catalog.natural.values();
                case COLLECTION -> CloudClient.catalog.collection.values();
                default -> List.of();
            };
            var known=new HashMap<Long,Entry>();
            for (var e:sourceSongs) known.put(e.track().id(),e);
            if (selected!=null) known.put(old,selected);
            sourceSongs=tracks.stream().filter(t->matches(t,q)).filter(t->page!=Page.CUSTOM ||
                customFilter==0 || t.audio().direct()==(customFilter==2)).map(t->{
                if (t.custom()) return new Entry(t,"",Access.FULL);
                var cached=known.get(t.id());
                if (cached!=null && cached.track().equals(t) && !cached.cover().isBlank()) return cached;
                var detail=Music.source.cachedDetail(t.id());
                if (detail!=null && detail.track().equals(t)) return detail;
                return cached!=null && cached.track().equals(t)?cached:new Entry(t,"",Access.UNKNOWN);
            }).toList();
        }
        placeholder=!q.isEmpty()?"没有匹配的歌曲":switch(page) {
            case CUSTOM -> customFilter!=0?"暂无此来源的歌曲":admin?"添加服务器文件或音频直链":"管理员还没有添加音乐";
            case FAVORITES -> "点击歌曲旁的爱心即可收藏";
            case RECENT -> Preferences.data.recordHistory?"听过的歌曲会显示在这里":"已暂停记录播放历史";
            case QUEUE -> "试听歌曲后可查看队列";
            default -> "从榜单或搜索结果添加歌曲";
        };
        project();
        if (songs.isEmpty()) clearSelection();
        else {
            int retained=indexOf(old);
            if (retained<0 && cachedCoversOnly) clearSelection();
            else if (retained<0) choose(songs.get(Math.clamp(cursor,0,songs.size()-1)));
            else if (songs.get(retained)!=selected) choose(songs.get(retained));
            else cursor=retained;
        }
    }
    private boolean filterable() {return page!=Page.PLAYLISTS && page!=Page.QUEUE;}
    private SongFilter mode() {return filterable()?Preferences.data.songFilter:SongFilter.OFF;}
    private void clearSelection() {
        selected=menuSong=null;detailSerial++;checking=false;lookupAt=removeUntil=0;detailError="";
        cursor=Math.clamp(cursor,0,Math.max(0,songs.size()-1));
    }
    private void project() {
        songs=mode().apply(sourceSongs,Preferences.data.keepUnknown,Music.source);
        if (!admin && mode()==SongFilter.RECORD) songs=songs.stream().filter(e->canBurn(e.track())).toList();
        clampScroll();
        if (selected==null) return;
        int i=indexOf(selected.track().id());
        if (i<0) clearSelection();
        else cursor=i;
    }
    private void filter(SongFilter mode,boolean keepUnknown) {
        filterOpen=false;
        if (mode==Preferences.data.songFilter && keepUnknown==Preferences.data.keepUnknown) return;
        Preferences.data.songFilter=mode;
        Preferences.data.keepUnknown=keepUnknown;
        // Changing the view is local. Don't fetch art for newly exposed rows,
        // automatically select a replacement, or rebuild the transport queue.
        cachedCoversOnly=true;
        start=0;
        project();
        if (selected!=null) reveal(cursor);
        else cursor=0;
        Preferences.save();
    }
    private int indexOf(long id) {
        for (int i=0;i<songs.size();i++) if (songs.get(i).track().id()==id) return i;
        return -1;
    }
    private void resetResults() {
        serial++;detailSerial++;start=cursor=0;filterAt=removeUntil=confirmUntil=lookupAt=0;
        status=detailError=pendingQuery="";loading=true;loadError=checking=false;
        placeholder="正在连接网易云音乐…";
        loader=null;sourceSongs=songs=List.of();playlists=List.of();selected=menuSong=null;
        filterOpen=cachedCoversOnly=false;
    }
    private void fetch(Supplier<List<Entry>> task) {
        int batch=serial;
        loader=task;
        Music.async(task).whenCompleteAsync((list,err)->{
            if (batch!=serial) return;
            loading=false;
            if (err!=null) {loadError=true;placeholder=Music.error(err);return;}
            sourceSongs=list;placeholder="没有找到匹配的歌曲";
            project();
            if (!songs.isEmpty() && !cachedCoversOnly) choose(songs.getFirst());
        },minecraft);
    }
    private void refresh() {
        cachedCoversOnly=false;
        if (!localPage() && !loadError) Music.source.invalidatePage(page==Page.QUERY?pendingQuery:"",page.id);
        if (page==Page.QUERY && loader!=null) {
            var task=loader;var query=pendingQuery;
            resetResults();pendingQuery=query;fetch(task);
        } else if (localPage()) refreshLocal();
        else loadTab(page);
    }
    private void remember(Page destination) {
        saveTab();
        if (!loading && !loadError) {
            history.push(snapshot());
            if (history.size()>16) history.removeLast();
        }
        page=destination;searchHint();resetResults();
    }
    private void back() {
        if (history.isEmpty()) {show(Page.HOT);return;}
        restore(history.pop());
    }
    private void query() {query(false);}
    private void query(boolean online) {
        String q=search.getValue().strip();
        search.moveCursorToEnd(false);
        if (page==Page.CUSTOM || localPage() && !online) {cachedCoversOnly=false;start=0;refreshLocal();reveal(cursor);clearFocus();return;}
        if (q.isEmpty()) {notice("请输入歌名、歌曲 ID 或网易云链接");focus(search,false);return;}
        clearFocus();
        if (page==Page.QUERY && q.equals(pendingQuery)) {
            if (loadError) refresh();
            else if (!loading) reveal(cursor);
            return;
        }
        remember(Page.QUERY);heading=Page.QUERY.label;
        pendingQuery=q;
        fetch(()->Music.source.search(q));
    }
    private void playlist(Playlist p) {
        remember(Page.QUERY);heading=p.title();search.setValue("");
        pendingQuery="https://music.163.com/playlist?id="+p.id();
        fetch(()->Music.source.playlist(p.id()));
    }
    private void choose(Entry song) {
        if (selected==null || selected.track().id()!=song.track().id()) {
            removeUntil=0;detailError="";
        }
        selected=song;
        int index=indexOf(song.track().id());
        if (index>=0) cursor=index;
        detailSerial++;
        checking=song.access()==Access.UNKNOWN;
        // Arrow-key navigation and typing can pass many rows in a few ticks.
        // Only fetch an unresolved detail if this row remains selected.
        lookupAt=!song.track().custom() && (checking || song.cover().isBlank() && Preferences.data.covers)?now()+150:0;
    }
    private void resolveDetail() {
        lookupAt=0;
        Entry song=selected;
        if (song==null || song.track().custom()) return;
        int n=detailSerial;
        Music.lookup(song.track().id()).whenCompleteAsync((detail,e)->{
            if (n!=detailSerial || selected==null) return;
            checking=false;
            if (e==null && detail!=null && detail.track().id()==song.track().id()) {
                selected=detail;
                detailError=detail.access()==Access.UNKNOWN?"未取得播放权限信息，点击重新校验":"";
                sourceSongs=sourceSongs.stream().map(item->item.track().id()==detail.track().id()?detail:item).toList();
                queue.update(detail);
                project();
                if (selected==null) {
                    cachedCoversOnly=true;
                    notice("这首歌不符合当前筛选条件，已隐藏");
                }
            } else if (song.access()==Access.UNKNOWN) detailError=Music.error(e);
        },minecraft);
    }
    private boolean playingSelection() {return selected!=null && Listening.selected(selected.track());}
    private void toggleSelected() {
        if (selected==null) {notice("请先选择歌曲");return;}
        if (playingSelection()) {toggleCurrent();return;}
        if (page==Page.QUEUE) {
            int next=queue.find(selected.track().id());
            if (next>=0) {moveQueue(next-queue.index());return;}
        }
        origin=snapshot();
        queue.begin(songs,selected,heading);
        playCurrent();
    }
    private void toggleCurrent() {
        if (queue.current()==null) {toggleSelected();return;}
        if (now()-lastToggle<190) return;
        playCurrent();
    }
    private void playCurrent() {
        lastToggle=now();
        var current=queue.current();
        if (current==null) return;
        if (Listening.selected(current.track()) && Listening.failed() &&
                (current.access()==Access.NONE || current.access()==Access.UNKNOWN || playingSelection() && !detailError.isEmpty())) {
            Music.source.invalidate(current.track().id());
            if (playingSelection()) choose(new Entry(current.track(),current.cover(),Access.UNKNOWN));
        }
        Listening.toggle(current);
    }
    private void moveQueue(int delta) {
        if (queue.current()==null && selected!=null) {
            origin=snapshot();queue.begin(songs,selected,heading);
        }
        boolean follow=page==Page.QUEUE || origin!=null && page==origin.page && pendingQuery.equals(origin.query)
            && (playingSelection() || Listening.current()==null);
        Entry entry=queue.advance(delta);
        if (entry==null) return;
        if (follow) {
            int index=indexOf(entry.track().id());
            if (index>=0) select(index,false);
        }
        playCurrent();
    }
    private void queueView() {
        if (queue.current()==null) {notice("请先试听歌曲");return;}
        if (page==Page.QUEUE) {back();return;}
        remember(Page.QUEUE);heading=Page.QUEUE.label;
        cursor=queue.index();search.setValue("");refreshLocal();reveal(cursor);
    }
    private void locate() {
        if (queue.current()==null) return;
        long id=queue.current().track().id();
        int i=indexOf(id);
        if (i<0 && origin!=null && origin.sourceSongs.stream().anyMatch(s->s.track().id()==id)) {
            remember(origin.page);
            restore(origin);
            i=indexOf(id);
        }
        if (i<0) {
            if (page!=Page.QUEUE) queueView();
            else {search.setValue("");refreshLocal();}
            i=indexOf(id);
        }
        if (i>=0) {select(i,false);start=i-rows/2;clampScroll();}
    }
    private void like(Track song) {
        boolean liked=library.toggle(song);
        if (page==Page.FAVORITES) refreshLocal();
        notice(!library.warning().isEmpty()?library.warning():(liked?"已收藏 · ":"已取消收藏 · ")+song.title());
    }
    private void forget(Track song) {
        library.forget(song.id());
        if (page==Page.RECENT) refreshLocal();
        notice("已移出播放历史 · "+song.title());
    }
    private void clearList() {
        if (doubleClick) return;
        boolean recent=page==Page.RECENT;
        if (confirmUntil<=now()) {
            confirmUntil=now()+4000;
            notice(recent?"再点一次清空全部播放历史，保留收藏":"再点一次移除队列中其他歌曲");
            return;
        }
        confirmUntil=0;
        if (recent) library.clearHistory(); else queue.keepCurrent();
        search.setValue("");refreshLocal();
        notice(recent?"已清空播放历史":"队列已保留当前歌曲");
    }
    private void nextUp(Entry song) {
        if (queue.next(song)) {
            if (page==Page.QUEUE) refreshLocal();
            notice("下一首播放 · "+song.track().title());
        } else notice(queue.current()==null?"请先开始试听":"当前正在试听这首歌");
    }
    private void copy(Track song) {
        minecraft.keyboardHandler.setClipboard(Long.toString(song.id()));notice("已复制歌曲 ID · "+song.id());
    }
    private void select(int at,boolean play) {
        if (at<0 || at>=size()) return;
        cachedCoversOnly=false;
        cursor=at;reveal(at);
        if (page==Page.PLAYLISTS) return;
        var entry=songs.get(at);
        if (selected==null || entry.track().id()!=selected.track().id()) choose(entry);
        if (play) toggleSelected();
    }
    public void updated(Wire.State state) {
        if (admin && !state.operator()) {onClose();return;}
        if (!admin && state.bench()!=0 && state.machine()!=null) {
            token=state.bench();machine=state.machine();unbindUntil=0;
            machineAt=minecraft.level==null?0:minecraft.level.getGameTime();
        }
        if (localPage()) refreshLocal();
    }
    @Override public void reply(String message) {
        if (message.equals("配置已保存")) message=switch(pending) {
            case "collect" -> "已加入典藏列表 · "+pendingTitle;
            case "remove" -> "已移出典藏列表 · "+pendingTitle;
            case "natural" -> "已加入自然曲库 · "+pendingTitle;
            case "unlist" -> "已移出自然曲库 · "+pendingTitle;
            case "removeCustom" -> "已移出自定义音乐 · "+pendingTitle;
            default -> message;
        };
        super.reply(message);
    }
    @Override public void tick() {
        super.tick();
        if (now()>=filterAt && filterAt!=0 && localPage()) {cachedCoversOnly=false;start=cursor=0;refreshLocal();reveal(cursor);}
        if ((page==Page.RECENT || page==Page.FAVORITES) && libraryVersion!=library.revision() && menuSong==null) refreshLocal();
        if (lookupAt!=0 && now()>=lookupAt) resolveDetail();
        if (!lastWarning.equals(library.warning())) {
            lastWarning=library.warning();if (!lastWarning.isEmpty()) notice(lastWarning);
        }
    }
    @Override public boolean mouseScrolled(double a,double b,double dx,double dy) {
        if (filterOpen || menuSong!=null) {menuSong=null;filterOpen=false;return true;}
        if (a>=mid && a<mid+listWidth && b>=top && b<foot) {
            cachedCoversOnly=false;start-=(int)Math.signum(dy)*Math.max(1,rows/3);clampScroll();return true;
        }
        if (b>=foot && b<y+h-4 && a>=x+w-(narrow?61:98) && a<x+w-4) {
            volume(Preferences.data.previewVolume+.05f*(float)dy);return true;
        }
        return super.mouseScrolled(a,b,dx,dy);
    }
    @Override public boolean keyPressed(KeyEvent e) {
        if (filterOpen || menuSong!=null) {
            if (e.isEscape()) {menuSong=null;filterOpen=false;return true;}
            return super.keyPressed(e);
        }
        boolean ctrl=e.hasControlDownWithQuirk();
        if (ctrl && e.key()==GLFW_KEY_F) {focus(search,true);return true;}
        if (search.isFocused()) {
            if (e.key()==GLFW_KEY_ENTER || e.key()==GLFW_KEY_KP_ENTER) {query(ctrl);return true;}
            return super.keyPressed(e);
        }
        if (ctrl && e.key()==GLFW_KEY_SPACE) {Listening.stopPreview();return true;}
        if (!ctrl && parent instanceof AbstractContainerScreen<?> && minecraft.options.keyInventory.matches(e)) {
            onClose();return true;
        }
        if (ctrl && e.key()==GLFW_KEY_D && selected!=null) {like(selected.track());return true;}
        if (ctrl && e.key()==GLFW_KEY_L) {locate();return true;}
        if (ctrl && e.key()==GLFW_KEY_Q) {queueView();return true;}
        if (ctrl && e.key()==GLFW_KEY_C && selected!=null) {copy(selected.track());return true;}
        if (ctrl && (e.key()==GLFW_KEY_LEFT || e.key()==GLFW_KEY_RIGHT)) {moveQueue(e.key()==GLFW_KEY_LEFT?-1:1);return true;}
        if (!focusedButton()) {
            if (e.isEscape() && !history.isEmpty()) {back();return true;}
            if (e.isUp() || e.isDown()) {select(cursor+(e.isDown()?1:-1),false);return true;}
            if (e.key()==GLFW_KEY_HOME || e.key()==GLFW_KEY_END) {select(e.key()==GLFW_KEY_HOME?0:size()-1,false);return true;}
            if (e.key()==GLFW_KEY_PAGE_UP || e.key()==GLFW_KEY_PAGE_DOWN) {
                select(Math.clamp(cursor+(e.key()==GLFW_KEY_PAGE_UP?-rows:rows),0,Math.max(0,size()-1)),false);return true;
            }
            if (e.key()==GLFW_KEY_SPACE) {toggleCurrent();return true;}
            if (e.key()==GLFW_KEY_ENTER || e.key()==GLFW_KEY_KP_ENTER) {
                if (page==Page.PLAYLISTS && cursor<playlists.size()) playlist(playlists.get(cursor));
                else toggleSelected();
                return true;
            }
            if (e.key()==GLFW_KEY_DELETE && selected!=null && page==Page.RECENT) {forget(selected.track());return true;}
        }
        return super.keyPressed(e);
    }
    @Override public void onClose() {
        if (!admin && token!=0) CloudClient.send(new Wire.Request("closeBench",0,token,""));
        Listening.clearPreview();
        serial++;detailSerial++;
        if (parent instanceof AbstractContainerScreen<?> && (minecraft.player==null || !minecraft.player.isAlive())) {
            minecraft.gui.setScreen(null);
        } else minecraft.gui.setScreen(parent);
    }
    @Override protected void draw() {
        drawShelf();drawList();drawDetail();drawPlayer();
    }
    private void drawShelf() {
        int a=x+4,height=foot-top;
        box(a,top,left,height,PINE);
        int step=compact?Math.min(22,(height-27)/(admin?9:7)):Math.min(25,(height-46)/(admin?11:8));
        int p=top+(compact?3:8);
        if (!compact) {text(narrow?"发现":"音乐库",a+8,p+2,SOFT);p+=17;}
        for (var tab:Page.values()) {
            if (tab==Page.QUERY || tab==Page.QUEUE || (!admin && (tab==Page.COLLECTION || tab==Page.NATURAL))) continue;
            if (!compact && (tab==Page.FAVORITES || tab==Page.COLLECTION)) {
                box(a+8,p+3,left-16,1,0xff41615a);p+=7;
            }
            boolean active=page==tab || page==Page.QUERY && !history.isEmpty() && history.peek().page==tab && tab==Page.PLAYLISTS;
            boolean over=over(a+3,p,left-6,step-1);
            if (active || over) {
                box(a+3,p,left-6,step-1,active?0xff32675c:0xff2b5851);
                if (active) box(a+3,p,2,step-1,GOLD);
            }
            int ty=p+(step-9)/2;
            if (!narrow) glyph(tab.icon,a+10,ty-2,active?GOLD:tab==Page.FAVORITES?CORAL:MINT);
            text(tab.label,a+(narrow?8:28),ty,active?GOLD:WHITE);
            int count=switch(tab) {
                case CUSTOM -> CloudClient.catalog.custom.size();
                case COLLECTION -> CloudClient.catalog.collection.size();
                case NATURAL -> CloudClient.catalog.natural.size();
                case FAVORITES -> library.favoriteCount();
                case RECENT -> library.historyCount();
                default -> 0;
            };
            if (count>0 && left>=90 && font.width(tab.label)+font.width(""+count)<left-37) right(count>999?"999+":""+count,a+left-7,ty,SOFT);
            zone("tab."+tab.name(),a+3,p,left-6,step-1,()->show(tab));
            if (tab==Page.CUSTOM) hint(a+3,p,left-6,step-1,"自定义音乐 · "+count+" 首\n服务器文件与音频直链");
            if (tab==Page.FAVORITES || tab==Page.RECENT)
                hint(a+3,p,left-6,step-1,tab==Page.FAVORITES?"本机收藏 · "+count+" 首":"本机历史 · 最近 "+PersonalLibrary.HISTORY_LIMIT+" 首");
            p+=step;
        }
        Runnable settings=()->minecraft.gui.setScreen(new SettingsScreen(this));
        Runnable policy=()->minecraft.gui.setScreen(new PolicyScreen(this));
        if (compact) {
            int by=foot-23;
            if (admin) plain("policy",a+3,by,left/2-3,20,Icon.SHIELD,GOLD,"管理设置",policy);
            plain("settings",a+(admin?left/2:3),by,(admin?left-left/2-3:left-6),20,Icon.SETTINGS,MINT,"播放设置",settings);
        } else {
            int by=foot-step-6,first=admin?by-step:by;
            if (first>p+3) box(a+8,first-4,left-16,1,0xff41615a);
            if (admin) shelfAction("policy",a,first,step,Icon.SHIELD,"管理设置",policy);
            shelfAction("settings",a,by,step,Icon.SETTINGS,"播放设置",settings);
        }
    }
    private void shelfAction(String key,int a,int b,int step,Icon icon,String label,Runnable click) {
        if (over(a+3,b,left-6,step)) box(a+3,b,left-6,step-1,0xff306356);
        if (!narrow) glyph(icon,a+10,b+step/2-6,SOFT);
        text(label,a+(narrow?8:28),b+step/2-4,WHITE);
        zone(key,a+3,b,left-6,step,click);
    }
    private void drawList() {
        int a=mid,gap=narrow?5:8,end=a+listWidth-gap,py=top+(compact?4:7),bh=compact?18:21;
        box(a,top,listWidth,foot-top,CREAM);
        int clear=end-searchButtonWidth();
        if (!search.isFocused()) hint(a+gap,py,clear-a-gap,bh,page==Page.CUSTOM?"仅在本服自定义音乐中筛选":localPage()?"输入即可筛选 · Ctrl+Enter 在网易云搜索":"搜索歌曲或歌单链接  Ctrl+F");
        if (page==Page.CUSTOM) {
            if (admin) button("addCustom",clear,py,end-clear,bh,Icon.PLUS,narrow?"":"添加",TEAL,
                "添加自定义音乐 · 上传文件或添加直链",busy()?null:this::addCustom);
            else button("search",clear,py,end-clear,bh,Icon.FIND,narrow?"":"查找",TEAL,"筛选自定义音乐",this::query);
        } else if (localPage()) {
            button("search",clear,py,end-clear,bh,Icon.FIND,narrow?"":"搜网易云",TEAL,
                "在网易云搜索当前输入  Ctrl+Enter",()->query(true));
        } else button("search",clear,py,end-clear,bh,Icon.FIND,narrow?"":"搜索",TEAL,"搜索  Enter",this::query);
        int head=listY-(compact?20:22);
        int titleX=a+gap;
        if (!history.isEmpty()) {
            plain("back",titleX-2,head,18,17,Icon.BACK,TEAL,"返回上一页  Esc",this::back);
            titleX+=18;
        }
        int n=size(),limit=end;
        if (n>rows) {
            plain("prevPage",end-36,head,18,17,Icon.LEFT,TEAL,"上一页  PgUp",start==0?null:()->{cachedCoversOnly=false;start-=rows;clampScroll();});
            plain("nextPage",end-18,head,18,17,Icon.RIGHT,TEAL,"下一页  PgDn",start+rows>=n?null:()->{cachedCoversOnly=false;start+=rows;clampScroll();});
            limit-=38;
        }
        if (!loading && !localPage()) {
            plain("reload",limit-18,head,18,17,Icon.REPEAT,TEAL,"重新加载当前内容",this::refresh);
            limit-=20;
        }
        if (page==Page.RECENT && library.historyCount()>0 || page==Page.QUEUE && queue.size()>1) {
            boolean confirm=confirmUntil>now();
            int bw=narrow?19:50;
            plain("clearList",limit-bw,head,bw,17,confirm?Icon.ALERT:Icon.DELETE,confirm?RED:WOOD,
                page==Page.RECENT?"清空全部历史，保留收藏":"只保留当前歌曲",this::clearList);
            if (!narrow) {
                box(limit-bw,head,bw,17,confirm?0xffffd8bd:over(limit-bw,head,bw,17)?SAND:CREAM);
                glyph(confirm?Icon.ALERT:Icon.DELETE,limit-bw+2,head+2,confirm?RED:WOOD);
                text(confirm?"确认？":"清空",limit-bw+18,head+4,confirm?RED:WOOD);
            }
            limit-=bw+2;
        }
        if (page==Page.CUSTOM) {
            int bw=limit-titleX>=162?63:19;
            String source=switch(customFilter){case 1->"服务器文件";case 2->"音频直链";default->"全部来源";};
            button("customSource",limit-bw,head,bw,17,customFilter==0?Icon.LISTS:customFilter==1?Icon.DOWNLOAD:Icon.AUDIO,
                bw>19?source:"",customFilter==0?SAND:TEAL,source+" · 点击切换全部 / 文件 / 直链",()->{
                    customFilter=(customFilter+1)%3;
                    start=cursor=0;cachedCoversOnly=false;refreshLocal();
                });
            limit-=bw+3;
        }
        int hidden=sourceSongs.size()-n;
        if (filterable() && !loadError) {
            boolean on=mode()!=SongFilter.OFF;
            int bw=limit-titleX>=136?56:19;
            int fx=limit-bw;
            boolean over=over(fx,head,bw,17);
            if (on || over) box(fx,head,bw,17,on?TEAL:SAND);
            glyph(Icon.FILTER,fx+4,head+2,on?WHITE:TEAL);
            if (bw>19) text(on?mode().label:"筛选",fx+20,head+5,on?WHITE:TEAL);
            zone("filter",fx,head,bw,17,()->{
                menuX=Math.clamp(fx+bw-176,x+6,x+w-182);
                menuY=Math.min(listY-1,foot-117);
                filterOpen=true;
            });
            hint(fx,head,bw,17,"歌曲筛选 · "+mode().label+(on?" · 已隐藏 "+hidden+" 首":"")+"\n仅使用已有授权信息，切换不联网");
            limit-=bw+3;
        }
        String suffix=n>0 && !narrow?"  ·  "+n+(hidden>0?"/"+sourceSongs.size():"")+" 首":"";
        if (font.width(suffix)>limit-titleX-38) suffix="";
        String title=shorten(heading,limit-titleX-font.width(suffix)-2);
        text(title,titleX,head+5,TEXT);
        if (!title.equals(heading)) hint(titleX,head,limit-titleX,17,heading);
        text(suffix,titleX+font.width(title),head+5,FAINT);
        if (n>rows && listWidth>=230 && font.width(heading+suffix)<limit-titleX-63)
            right((start+1)+"–"+Math.min(n,start+rows),limit-4,head+5,FAINT);
        if (n==0) {
            int cx=a+listWidth/2,cy=listY+(foot-listY)/2;
            if (hidden>0) {
                glyph(Icon.FILTER,cx-6,cy-24,TEAL);
                center(shorten("已隐藏全部 "+hidden+" 首歌曲",listWidth-10),cx,cy-5,FAINT);
                button("unfilter",cx-35,cy+11,70,18,null,"关闭筛选",TEAL,"显示全部歌曲",
                    ()->filter(SongFilter.OFF,Preferences.data.keepUnknown));
                return;
            }
            if (loading) levels(cx-8,cy-18,TEAL);
            else glyph(loadError?Icon.ALERT:localPage()?page.icon:Icon.FIND,cx-6,cy-23,loadError?RED:TEAL);
            center(shorten(placeholder,listWidth-10),cx,cy-3,loadError?RED:FAINT);
            hint(a+5,cy-5,listWidth-10,13,placeholder);
            if (loadError) button("retry",cx-32,cy+14,64,18,Icon.REPEAT,"重试",TEAL,"",this::refresh);
            else if (page==Page.CUSTOM && search.getValue().isBlank()) {
                if (customFilter!=0) button("showAll",cx-34,cy+14,68,18,null,"全部来源",TEAL,"",()->{customFilter=0;refreshLocal();});
                else if (admin) button("newCustom",cx-41,cy+14,82,18,Icon.PLUS,"添加音乐",TEAL,"上传文件或添加直链",this::addCustom);
            }
            else if (localPage() && search.getValue().isBlank())
                button("browse",cx-34,cy+14,68,18,null,"去热歌榜",TEAL,"",()->show(Page.HOT));
            else if (localPage())
                button("showAll",cx-34,cy+14,68,18,null,"清除筛选",TEAL,"",()->{search.setValue("");refreshLocal();});
            return;
        }
        int rowX=a+(narrow?3:6), rowW=a+listWidth-rowX-(n>rows?9:6);
        for (int i=start;i<Math.min(n,start+rows);i++) drawRow(i,rowX,listY+(i-start)*row,rowW);
        if (n>rows) {
            int length=rows*row-1,mark=Math.max(12,length*rows/n),sx=a+listWidth-8;
            int thumb=listY+(length-mark)*start/(n-rows);
            box(sx+2,listY,3,length,LINE);
            box(sx+1,thumb,5,mark,over(sx,listY,8,length)?PINE:TEAL);
            zone("bar.scroll",sx,listY,8,length,(u,v)->{
                cachedCoversOnly=false;
                int offset=v>=thumb && v<thumb+mark?v-thumb:mark/2;
                startDrag(u,v,(px,point)->{
                    start=Math.round((point-listY-offset)*(n-rows)/(float)(length-mark));clampScroll();
                },null);
            });
            if (over(sx,listY,8,length)) g.requestCursor(com.mojang.blaze3d.platform.cursor.CursorTypes.RESIZE_NS);
        }
    }
    private void drawRow(int idx,int a,int b,int ww) {
        var pl=page==Page.PLAYLISTS?playlists.get(idx):null;
        var e=pl==null?songs.get(idx):null;
        var track=e==null?null:e.track();
        boolean chosen=e!=null && selected!=null && track.id()==selected.track().id();
        boolean hover=over(a,b,ww,row-1);
        boolean playing=Listening.selected(track),active=playing && Listening.playing();
        box(a,b,ww,row-1,chosen?LIME:hover?0xfffffbed:idx%2==0?PAPER:0xfff9eed7);
        if (chosen || (pl!=null && cursor==idx)) box(a,b,2,row-1,TEAL);
        boolean numbered=ww>=230;
        int side=Math.min(24,row-5),tx=a+(numbered?23:5),ty=b+(row-side)/2;
        if (numbered) {
            if (active) levels(a+4,b+row/2-5,TEAL);
            else if (playing) glyph(Listening.failed()?Icon.ALERT:Icon.AUDIO,a+6,b+row/2-6,Listening.failed()?RED:TEAL);
            else center(""+(idx+1),a+12,b+row/2-4,chosen?TEAL:FAINT);
        }
        image(Covers.cover(pl==null?e.cover():pl.cover(),pl==null?track.id():pl.id(),!cachedCoversOnly),tx,ty,side,side);
        if (hover && pl==null || playing && !numbered) {
            box(tx,ty,side,side,0x9405191b);
            glyph(active?Listening.buffering()?Icon.STOP:Icon.PAUSE:Icon.PLAY,tx+(side-12)/2,ty+(side-12)/2,WHITE);
        }
        int sx=tx+side+5,end=a+ww-3;
        String title=pl==null?track.title():pl.title();
        String sub=pl==null?track.artist():pl.count()+" 首歌曲";
        if (track!=null && track.custom()) sub=(track.audio().direct()?"直链":"文件")+" · "+sub;
        boolean unknown=e!=null && mode()!=SongFilter.OFF && e.access()==Access.UNKNOWN;
        boolean restricted=e!=null && (unknown || e.access()==Access.NONE || e.access()==Access.PREVIEW);
        var visit=e!=null && page==Page.RECENT?library.visit(track.id()):null;
        boolean recent=visit!=null;
        boolean more=e!=null && (recent || ww>=211 || page==Page.CUSTOM && admin);
        int likeW=e==null?0:19,moreW=more?18:0;
        int rightEdge=end-likeW-moreW-3;
        int reserve=pl!=null?18:recent && ww>=244?69:ww<184?0:35;
        int space=rightEdge-sx-reserve;
        int by=b+(row-20)/2;
        text(shorten(title,space),sx,by,playing?TEAL:chosen?PINE:TEXT);
        text(shorten(sub,space),sx,by+11,chosen?TEAL:FAINT);
        String note=track!=null && track.custom()?"\n"+track.audio().description()+" · "+CustomMedia.size(track.audio().bytes()):"";
        if (recent) {
            String source=visit.source()==PersonalLibrary.Source.PREVIEW?"面板试听":"附近唱片机";
            String stamp=STAMP.format(Instant.ofEpochMilli(visit.playedAt()));
            note="\n"+source+" · "+stamp;
            if (reserve>=69) {right(stamp,rightEdge,by,FAINT);right(source,rightEdge,by+11,TEAL);}
        }
        if (pl!=null) glyph(Icon.RIGHT,end-14,b+row/2-6,TEAL);
        else if (reserve==35) {
            right(Track.time(track.durationMs()),rightEdge,by+(restricted?0:5),FAINT);
            if (restricted) right(unknown?"待确认":e.access()==Access.NONE?"受限":"片段",rightEdge,by+11,unknown?WOOD:RED);
        }
        if (hover) {
            if (e!=null) hint(tx,b,side,row-1,(playing?Listening.control():"试听")+" · 仅自己可听");
            hint(sx,b,rightEdge-sx,row-1,title+" · "+sub+note+(unknown?"\n授权待确认，选择后校验":"")+(e!=null?"\n双击试听 · 右键更多操作":""));
        }
        zone("row."+idx,a,b,ww,row-1,(u,v)->{
            if (pl!=null) {cursor=idx;playlist(pl);}
            else {
                boolean cover=u>=tx && u<tx+side;
                if (!cover || !doubleClick) select(idx,cover || doubleClick);
            }
        });
        if (e==null) return;
        boolean liked=library.liked(track.id());
        plain("like."+idx,end-likeW-moreW,b,likeW,row-1,liked?Icon.LIKED:Icon.LIKE,liked?RED:FAINT,
            liked?"取消收藏":"加入我的收藏",()->{if (!doubleClick) like(track);});
        if (more) plain("more."+idx,end-moreW,b,moreW,row-1,recent?Icon.DELETE:Icon.MORE,FAINT,
            recent?"从播放历史移除":"更多操作 · 右键歌曲",()->{
                if (doubleClick) return;
                if (recent) forget(track);else openMenu(e,end-116,b+row/2);
            });
    }
    private void openMenu(Entry entry,int px,int py) {
        clearFocus();menuSong=entry;
        menuX=Math.clamp(px,x+6,x+w-124);
        menuY=Math.clamp(py,top+2,foot-109);
    }
    @Override public boolean mouseClicked(MouseButtonEvent event,boolean dbl) {
        if (event.button()==1) {
            if (filterOpen) {filterOpen=false;return true;}
            if (menuSong!=null) {menuSong=null;return true;}
            int px=(int)event.x(),py=(int)event.y();
            if (px>=mid+3 && px<mid+listWidth-8 && py>=listY && py<listY+row*rows) {
                int i=start+(py-listY)/row;
                if (i>=0 && i<songs.size()) {openMenu(songs.get(i),px,py);return true;}
            }
        }
        return super.mouseClicked(event,dbl);
    }
    private void drawFilter() {
        modal(()->filterOpen=false);
        int a=menuX,b=menuY;
        box(a+2,b+3,176,115,0x5408100b);
        box(a,b,176,115,INK);
        box(a+1,b+1,174,113,PAPER);
        box(a+1,b+1,174,19,PINE);
        text("歌曲筛选",a+8,b+6,WHITE);
        right("仅看已有授权信息",a+168,b+6,MINT);
        for (var f:SongFilter.values()) {
            int py=b+22+f.ordinal()*20;
            boolean checked=mode()==f;
            if (checked || over(a+3,py,170,20)) box(a+3,py,170,20,checked?LIME:CREAM);
            if (checked) glyph(Icon.CHECK,a+7,py+4,TEAL);
            text(f.label,a+23,py+6,checked?PINE:TEXT);
            right(switch(f) {
                case OFF -> "展示全部";
                case PREVIEW -> "含可试听片段";
                case RECORD -> "需要完整授权";
            },a+167,py+6,checked?TEAL:FAINT);
            zone("filter."+f.name(),a+3,py,170,20,()->filter(f,Preferences.data.keepUnknown));
        }
        box(a+6,b+84,164,1,LINE);
        toggleButton("filter.unknown",a+4,b+88,168,22,"筛选时保留待确认歌曲",Preferences.data.keepUnknown,
            "部分列表缺少授权信息，选择歌曲后才会校验。刻录还需通过服务器检查。",()->{
                filter(mode(),!Preferences.data.keepUnknown);
                filterOpen=true;
            });
    }
    private void option(int n,String key,Icon icon,String label,Runnable action) {
        int a=menuX+3,b=menuY+3+n*20;
        if (over(a,b,112,20)) box(a,b,112,20,LIME);
        glyph(icon,a+6,b+4,action==null?FAINT:TEAL);
        text(label,a+24,b+6,action==null?FAINT:TEXT);
        zone("menu."+key,a,b,112,20,()->{
            menuSong=null;
            if (action!=null) action.run();
        });
    }
    @Override protected void overlay() {
        if (filterOpen) {drawFilter();return;}
        if (menuSong==null) return;
        Entry e=menuSong;
        var song=e.track();
        boolean liked=library.liked(song.id()),current=Listening.selected(song);
        boolean removable=page==Page.RECENT || page==Page.QUEUE || page==Page.CUSTOM && admin;
        int height=removable?106:86;
        modal(()->menuSong=null);
        box(menuX+2,menuY+3,118,height,0x5408100b);
        box(menuX,menuY,118,height,INK);
        box(menuX+1,menuY+1,116,height-2,PAPER);
        option(0,"play",current && Listening.playing()?Icon.PAUSE:Icon.PLAY,current?Listening.control():"试听这首歌",
            ()->select(indexOf(song.id()),true));
        option(1,"next",Icon.ENQUEUE,"下一首播放",queue.current()==null || current?null:()->nextUp(e));
        option(2,"like",liked?Icon.LIKED:Icon.LIKE,liked?"取消收藏":"加入我的收藏",()->like(song));
        option(3,"copy",Icon.COPY,"复制歌曲 ID",()->copy(song));
        if (page==Page.CUSTOM && admin) option(4,"removeCustom",Icon.DELETE,"移出自定义音乐",
            ()->minecraft.gui.setScreen(new RemoveCustomScreen(this,song)));
        if (page==Page.RECENT) option(4,"remove",Icon.DELETE,"移出播放历史",()->forget(song));
        if (page==Page.QUEUE) option(4,"remove",Icon.DELETE,"移出试听队列",current?null:()->{
            if (queue.remove(song.id())) {refreshLocal();notice("已移出试听队列");}
        });
    }
    private void levels(int a,int b,int color) {
        for (int k=0;k<4;k++) {
            int bar=3+(int)(3.6*(1+Math.sin(now()/133.0+k*1.7)));
            box(a+k*4,b+10-bar,2,bar,color);
        }
    }
    private void drawDetail() {
        int a=mid+listWidth, cx=a+right/2, height=foot-top;
        box(a,top,right,height,PAPER);box(a,top,1,height,LINE);
        if (page==Page.PLAYLISTS && cursor<playlists.size()) {
            int at=cursor;
            if (over(mid,listY,listWidth-9,row*rows)) at=Math.min(playlists.size()-1,start+(my-listY)/row);
            var pl=playlists.get(at);
            int side=Math.min(right-24,height-79),py=top+(height-side-58)/2;
            box(cx-side/2+2,py+2,side,side,LINE);
            image(Covers.cover(pl.cover(),pl.id()),cx-side/2,py,side,side);
            center(shorten(pl.title(),right-12),cx,py+side+8,TEXT);
            center(pl.count()+" 首歌曲",cx,py+side+21,FAINT);
            button("playlist",a+10,py+side+38,right-20,20,Icon.LISTS,"打开歌单",TEAL,pl.title(),()->playlist(playlists.get(cursor)));
            return;
        }
        if (selected==null) {
            int middle=top+(height-(admin?0:compact?56:72))/2;
            image(CloudVinyl.id("textures/gui/logo.png"),cx-20,middle-36,40,40);
            center(page==Page.PLAYLISTS?"打开歌单":"选择一首歌",cx,middle+13,FAINT);
            if (!admin) drawBench(null,a+6,foot-(compact?58:74),right-12,compact?16:20,compact?18:23);
            return;
        }
        var song=selected.track();
        int bh=compact?16:20, gutter=compact?2:3;
        int bottom=foot-(compact?4:7), step=bh+gutter, actions=bottom-(admin?5:4)*step+gutter;
        int bx=a+(narrow?5:8),bw=right-(narrow?10:16);
        int coverRoom=actions-top-(compact?48:67);
        int side=Math.clamp(coverRoom,22,right-31), py=top+(compact?4:9);
        int sx=cx-side/2-Math.min(9,side/6);
        int vinyl=Math.max(18,side-side/12);
        int vx=sx+side-vinyl+Math.min(20,right/7), vy=py+(side-vinyl)/2;
        image(CloudVinyl.id("textures/item/"+(admin?"collector":"record")+".png"),vx,vy,vinyl,vinyl);
        box(sx,py,side+2,side+2,0x550b191a);
        outline(sx-1,py-1,side+2,side+2,INK);
        image(Covers.cover(selected.cover(),song.id(),!cachedCoversOnly),sx,py,side,side);
        boolean active=Listening.selected(song) && Listening.playing();
        if (over(sx,py,vx+vinyl-sx,side)) {
            box(sx,py,side,side,0x9405191b);
            glyph(active?Listening.buffering()?Icon.STOP:Icon.PAUSE:Icon.PLAY,sx+side/2-6,py+side/2-6,WHITE);
        } else if (active) {
            box(sx+2,py+side-16,20,14,0xc6152928);
            levels(sx+5,py+side-14,MINT);
        }
        zone("cover",sx,py,vx+vinyl-sx,side,()->{if (!doubleClick) toggleSelected();});
        hint(sx,py,vx+vinyl-sx,side,(playingSelection()?Listening.control():"试听所选歌曲")+"  Enter");
        int ty=py+side+(compact?4:6);
        center(shorten(song.title(),right-9),cx,ty,TEXT);
        center(shorten(song.artist(),right-9),cx,ty+11,FAINT);
        int accessY=actions-(compact?13:15);
        int idY=ty+23;
        boolean showId=idY+10<=accessY;
        if (showId) {
            String value=song.custom()?song.audio().format()+" · "+Track.time(song.durationMs()):"#"+song.id();
            center(shorten(value,bw-10),cx-4,idY,over(bx,idY-1,bw,11)?TEAL:FAINT);
            glyph(Icon.COPY,cx+Math.min(bw-10,font.width(value))/2-1,idY-2,FAINT);
        }
        int labelH=showId?34:21;
        hint(bx,ty-1,bw,labelH,song.title()+" · "+song.artist()+"\n点击复制歌曲 ID  #"+song.id());
        zone("copy",bx,ty-1,bw,labelH,()->copy(song));
        String access=song.custom()?song.sourceLabel():switch(selected.access()) {
            case FULL -> "可完整播放";
            case PREVIEW -> "仅可试听片段";
            case NONE -> "暂无播放授权";
            case UNKNOWN -> checking?"正在校验…":"重新校验";
        };
        int ink=switch(selected.access()) {
            case FULL -> TEAL;
            case PREVIEW -> WOOD;
            case NONE -> RED;
            case UNKNOWN -> checking?FAINT:RED;
        };
        int l=cx-(font.width(access)+15)/2;
        glyph(switch(selected.access()) {
            case FULL -> Icon.CHECK; case PREVIEW -> Icon.AUDIO; case NONE -> Icon.LOCK; case UNKNOWN -> Icon.REPEAT;
        },l,accessY-2,ink);
        text(access,l+15,accessY,ink);
        if (!detailError.isEmpty()) {
            hint(bx,accessY-2,bw,12,detailError+" · 点击重试");
            zone("detail",bx,accessY-2,bw,12,()->{
                if (!checking) { Music.source.invalidate(song.id()); choose(selected); }
            });
        }
        boolean liked=library.liked(song.id());
        int segment=bw>=119?(bw-27)/2:bw-45;
        String control=playingSelection()?Listening.control():"试听";
        Icon icon=active?Listening.buffering()?Icon.STOP:Icon.PAUSE:playingSelection() && Listening.failed()?Icon.REPEAT:Icon.PLAY;
        button("playSelected",bx,actions,segment,bh,icon,control,TEAL,"试听所选歌曲  Enter\n试听时暂时静音其他游戏声音",()->{if (!doubleClick) toggleSelected();});
        int likeW=bw-segment-25;
        button("favorite",bx+segment+3,actions,likeW,bh,liked?Icon.LIKED:Icon.LIKE,likeW<50?"":liked?"已收藏":"收藏",
            liked?RED:SAND,liked?"取消本机收藏  Ctrl+D":"加入我的收藏  Ctrl+D",()->{if (!doubleClick) like(song);});
        button("enqueue",bx+bw-19,actions,19,bh,Icon.ENQUEUE,"",SAND,
            queue.current()==null?"请先开始试听":playingSelection()?"当前正在试听":"下一首播放",
            queue.current()!=null && !playingSelection()?()->nextUp(selected):null);
        if (admin) drawAdmin(song,bx,actions+step,bw,bh,step);
        else drawBench(song,bx,actions+step,bw,bh,step);
    }
    private boolean restricted() {
        return selected.access()==Access.PREVIEW || selected.access()==Access.NONE;
    }
    private void drawAdmin(Track song,int bx,int py,int bw,int bh,int step) {
        long id=song.id();
        var cfg=CloudClient.catalog;
        boolean in=cfg.collection.containsKey(id), natural=cfg.natural.containsKey(id);
        boolean full=selected.access()==Access.FULL && (!song.custom() || cfg.findCustom(id)!=null), confirm=in && removeUntil>now();
        String cannot=song.custom()?"本服未收录此曲":checking?"正在校验播放权限":!detailError.isEmpty()?detailError:"需要网易云完整播放授权";
        button("give",bx,py,bw,bh,Icon.DOWNLOAD,pending.equals("give")?"正在领取":"领取典藏唱片",GOLD,full?"直接发到背包，不会自动加入列表":cannot,
            busy() || !full?null:()->action("give",id));
        button("collection",bx,py+step,bw,bh,confirm?Icon.ALERT:in?Icon.CHECK:Icon.PLUS,
            confirm?"确认移出？":in?"已加入典藏列表":"加入典藏列表",confirm?RED:in?LIME:TEAL,
            in?cfg.recipes.containsKey(id)?"移出将同时删除本歌配方，再点一次确认":"点击移出，现有唱片仍保留":
            full?"在创造物品栏、JEI 和任务选择器中显示":cannot,
            busy() || !in && !full?null:()->{
                if (in && cfg.recipes.containsKey(id) && !confirm) {removeUntil=now()+4000;notice("移出后将删除此歌配方，再点一次确认");return;}
                action(in?"remove":"collect",id);
            });
        button("natural",bx,py+step*2,bw,bh,natural?Icon.CHECK:Icon.PLUS,natural?"已加入自然曲库":"加入自然曲库",natural?LIME:TEAL,
            natural?"点击移出自然生成曲库":full?"允许以标准版出现在战利品或村民交易中":cannot,
            busy() || !natural && !full?null:()->action(natural?"unlist":"natural",id));
        int half=(bw-3)/2;
        button("recipe",bx,py+step*3,half,bh,Icon.GRID,narrow?"配方":cfg.recipes.containsKey(id)?"改配方":"配方",SAND,
            in?"为本歌设置典藏配方":"先加入典藏列表",!in || busy()?null:()->minecraft.gui.setScreen(new RecipeScreen(this,song)));
        button("lists",bx+half+3,py+step*3,bw-half-3,bh,Icon.SHIELD,"名单",SAND,"管理这首歌的刻录权限",
            busy()?null:()->minecraft.gui.setScreen(new PolicyScreen(this,id)));
    }
    private void addCustom() {
        if (admin && CloudClient.operator) minecraft.gui.setScreen(new CustomMusicScreen(this));
    }
    void removeCustom(Track song) {
        pendingTitle=song.title();
        request("removeCustom",song.id(),"");
    }
    void published(Track song) {
        customFilter=0;start=cursor=0;cachedCoversOnly=false;
        search.setValue("");refreshLocal();
        int at=indexOf(song.id());
        if (at>=0) {choose(songs.get(at));reveal(at);}
        notice("已添加自定义音乐 · "+song.title());
    }
    private static boolean canBurn(Track song) {
        if (song==null || !song.custom()) return true;
        var catalog=CloudClient.catalog;
        return catalog.custom.containsKey(song.id()) && (song.audio().direct()?catalog.allowDirectEngraving:catalog.allowFileEngraving);
    }
    private void drawBench(Track song,int bx,int py,int bw,int bh,int step) {
        var bound=machine==null?null:machine.bound();
        boolean working=machine!=null && machine.phase()==EngraverBlock.Phase.WORKING;
        boolean ready=machine!=null && machine.phase()==EngraverBlock.Phase.READY;
        boolean locked=working || ready;
        boolean same=bound!=null && song!=null && bound.id()==song.id();
        boolean enabled=CloudClient.catalog.engraving && canBurn(song);
        boolean full=song!=null && selected.access()==Access.FULL;
        int col=bound==null?FAINT:ready?TEAL:working?WOOD:TEXT;
        int remove=bound!=null && !locked?bh:0;
        box(bx,py,bw,bh,bound==null?CREAM:ready?LIME:SAND);
        glyph(working?Icon.CLOCK:ready?Icon.CHECK:Icon.DISC,bx+3,py+(bh-12)/2,col);
        String label=bound==null?"尚未绑定":(narrow?"":"已绑 · ")+bound.title();
        text(shorten(label,bw-remove-21),bx+18,py+(bh-8)/2,col);
        hint(bx,py,bw-remove,bh,bound==null?"每台刻录机单独保存一首歌曲":
            "当前绑定 · "+bound.title()+" / "+bound.artist()+"  #"+bound.id()+"\n取出唱片后保留绑定，可连续刻录");
        if (remove>0) {
            boolean confirm=now()<unbindUntil;
            plain("unbind",bx+bw-remove,py,remove,bh,confirm?Icon.ALERT:Icon.CLEAR,confirm?RED:WOOD,
                confirm?"再次点击清除绑定":"清除这台刻录机的歌曲绑定",busy()?null:()->{
                    if (doubleClick) return;
                    if (!confirm) {unbindUntil=now()+4000;notice("再次点击 × 清除歌曲绑定");return;}
                    request("unbind",0,token,"");
                });
        }
        String info=working?"正在刻录，请稍候":ready?"关闭面板后右键取碟":
            !canBurn(song)?"服务器未开放此音源刻录":!enabled?"服务器已暂停玩家刻录":same?"已绑定，可重复刻录":"绑定时不消耗唱片";
        String why=locked?info:!enabled?info:!full?"需要完整播放授权":
            "手持空白唱片右键放入，刻录 5–15 秒\n完成后再次右键，弹出一张标准版唱片";
        long left=working && minecraft.level!=null
            ? Math.max(0,machine.ticks()-Math.max(0,minecraft.level.getGameTime()-machineAt)) : 0;
        String action=working?(left>0?"刻录中 · "+((left+19)/20)+" 秒":"正在收尾…"):ready?"已完成 · 待取碟":!enabled?"刻录已关闭":
            busy()?"正在保存…":same?"已绑定此曲":checking?"正在校验…":!full?"此曲不可绑定":
            bound==null?(narrow?"绑定歌曲":"绑定到刻录机"):"更换绑定歌曲";
        button("bind",bx,py+step,bw,bh,same || ready?Icon.CHECK:working?Icon.CLOCK:Icon.DISC,action,GOLD,why,
            locked || !enabled || busy() || !full || same || machine==null?null:()->action("bind",song.id()));
        String next=working?"完成后右键取碟":ready?"右键弹出标准版唱片":!canBurn(song)?"仅可试听与收藏":
            bound==null?"绑定后手持空白唱片":narrow?"空白碟右键刻录":"手持空白唱片右键刻录";
        center(shorten(next,bw),bx+bw/2,py+step*2+(bh-8)/2,bound==null?FAINT:TEAL);
        hint(bx,py+step*2,bw,bh,info+"\n刻录需要 5–15 秒，完成后右键取碟");
    }
    private void action(String action,long id) {
        if (busy() || doubleClick || now()-lastAction<260 || selected==null || selected.track().id()!=id) return;
        if (!action.equals("remove") && !action.equals("unlist") && restricted()) {
            notice("此曲目暂不支持完整播放");return;
        }
        removeUntil=0;lastAction=now();pendingTitle=selected.track().title();
        request(action,id,action.equals("bind")?token:CloudClient.catalog.revision,"");
    }
    private void volume(float value) {
        Preferences.data.previewVolume=Math.clamp(value,0f,1f);
        if (value>0) lastVolume=Preferences.data.previewVolume;
    }
    private void mute() {
        if (Preferences.data.previewVolume>0) {lastVolume=Preferences.data.previewVolume;volume(0);}
        else volume(lastVolume);
    }
    private void drawPlayer() {
        box(x+4,foot,w-8,y+h-4-foot,DEEP);
        box(x+4,foot,w-8,1,0xff437366);
        boolean active=Listening.current()!=null;
        var track=active?Listening.current():selected==null?null:selected.track();
        boolean play=active && Listening.playing(),error=active && Listening.failed();
        long total=active?Listening.length():track==null?0:track.durationMs();
        long elapsed=active?(scrub>=0?(long)(total*scrub):Listening.position()):0;
        int py=foot+(compact?9:12),xx=x+(narrow?7:12),pw=narrow?42:54;
        boolean prev=active?queue.has(-1):selected!=null && cursor>0;
        boolean next=active?queue.has(1):selected!=null && cursor+1<songs.size();
        plain("prev",xx,py,18,22,Icon.PREV,WHITE,"上一首  Ctrl+←",prev?()->moveQueue(-1):null);
        var icon=play?Listening.buffering()?Icon.STOP:Icon.PAUSE:error?Icon.REPEAT:Icon.PLAY;
        button("preview",xx+20,py,pw,22,icon,active?Listening.control():"试听",error?RED:GOLD,
            "控制当前试听 · 空格键切换\n试听时暂时静音其他游戏声音",track==null?null:()->{if (!doubleClick) toggleCurrent();});
        plain("next",xx+22+pw,py,18,22,Icon.NEXT,WHITE,"下一首  Ctrl+→",next?()->moveQueue(1):null);
        plain("stop",xx+41+pw,py,18,22,Icon.STOP,CORAL,"停止试听并保留队列  Ctrl+空格",
            Listening.canStop()?Listening::stopPreview:null);
        int bx=xx+pw+(narrow?62:67),volumeW=narrow?44:75,vx=x+w-volumeW-(narrow?10:16);
        int qx=vx-(narrow?26:34),end=qx-(narrow?6:10);
        int by=foot+(compact?7:9),barY=foot+(compact?28:33);
        plain("queue",qx,py,20,22,Icon.QUEUE,page==Page.QUEUE?GOLD:MINT,
            active?"试听队列 · "+queue.origin()+" · "+(queue.index()+1)+" / "+queue.size()+"  Ctrl+Q":"开始试听后可查看队列",active?this::queueView:null);
        String timing=Track.time(elapsed)+(narrow?"/":" / ")+Track.time(total);
        String message=track==null?(page==Page.PLAYLISTS?"选择歌单查看歌曲":"请先选择歌曲"):
            active?Listening.status():selected.access()==Access.NONE?"网易云暂未提供试听授权":!detailError.isEmpty()?detailError:
            Listening.muted()?"当前已静音":narrow?"双击试听":"点封面或双击试听 · 仅自己可听";
        int color=error || !active && selected!=null && (selected.access()==Access.NONE || !detailError.isEmpty())?CORAL:
            active && Listening.buffering() || Listening.muted()?GOLD:active?MINT:SOFT;
        String label=message;
        boolean showName=active && !error && !Listening.buffering() && !Listening.muted();
        if (showName) label=track.title()+(narrow?"":"  ·  "+track.artist()+"  /  "+message);
        int textX=bx+(active && !error?16:0);
        boolean timeFits=font.width(timing)+(showName?55:font.width(message))+6<=end-textX;
        int messageEnd=timeFits?end-font.width(timing)-6:end;
        if (error && !narrow) {
            int available=messageEnd-textX-font.width(message+"  ·  ");
            if (available>=32) label=shorten(track.title(),available)+"  ·  "+message;
        }
        // The compact player already has a retry button. Keep the HTTP status legible.
        if (error && font.width(label)>messageEnd-textX) label=label.replace("，请重试","");
        if (timeFits) right(timing,end,by,WHITE);
        if (active) {
            if (!error) glyph(Icon.LOCATE,bx,by-2,MINT);
            if (over(bx,by-4,messageEnd-bx,16)) color=error?CORAL:WHITE;
            zone("locate",bx,by-4,messageEnd-bx,16,this::locate);
            hint(bx,by-4,messageEnd-bx,16,track.title()+" · "+track.artist()+"\n"+message+" · "+timing+"\n定位当前歌曲  Ctrl+L");
        } else hint(bx,by-4,messageEnd-bx,16,message);
        text(shorten(label,messageEnd-textX),textX,by,color);
        boolean seek=active && Listening.canSeek();
        bar("bar.progress",bx,barY,end-bx,total>0?elapsed/(float)total:0,MINT,
            seek?f->{if (Listening.selected(track)) Listening.seek(f);}:null,false);
        if (seek && (scrub>=0 || over(bx,barY-7,end-bx,14))) {
            float f=scrub>=0?scrub:Math.clamp((mx-bx)/(float)(end-bx-1),0f,1f);
            tooltip(Track.time((long)(total*f))+" / "+Track.time(total));
        } else if (!seek && track!=null) hint(bx,barY-7,end-bx,14,"开始试听后可拖动进度");
        float volume=Preferences.data.previewVolume;
        plain("mute",vx-2,by-4,18,16,volume==0?Icon.MUTE:Icon.AUDIO,GOLD,volume==0?"恢复试听音量":"静音 · 滚轮微调",this::mute);
        right(Math.round(volume*100)+"%",vx+volumeW,by,GOLD);
        bar("bar.volume",vx,barY,volumeW,volume,GOLD,this::volume,true);
    }
}
