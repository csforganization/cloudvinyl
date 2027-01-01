package dev.limao.cloudvinyl.client;

import com.google.gson.*;
import com.google.gson.annotations.JsonAdapter;
import java.lang.reflect.Type;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;

/** One immutable set of local controls. Only the resulting profile reaches the mixer. */
@JsonAdapter(AcousticSettings.Json.class)
final class AcousticSettings {
    enum Parameter {
        RAYS("rays",12,48,2,24," 条","采样射线","每轮从听者发出的射线数，上下半球各占一半。所有唱片机共用"),
        BOUNCES("bounces",1,8,1,3," 次","反射次数","每条采样射线的反弹上限。直达声和镜面反射单独检查"),
        RANGE("range",12,64,1,50," 格","探测距离","每段采样射线的最远距离，不改变唱片机的 64 格收听范围"),
        ADAPTATION("adaptation",0,100,1,65,"%","环境适应","按反射间距、材质和声音逸出程度调整尾音。设为 0 沿用原有房间效果"),
        OCCLUSION("occlusion",0,150,1,100,"%","隔墙衰减","越高，声音穿过实体后越轻、越闷。水下和树叶的滤波独立保留"),
        DIFFRACTION("diffraction",0,125,1,100,"%","绕行音量","调节从门洞、墙边和转角绕来的声音。设为 0 关闭绕行"),
        REFLECTIONS("reflections",0,125,1,100,"%","反射音量","调节墙面、地面及混响尾音的音量，不影响直达声和绕行声"),
        DECAY("decay",50,150,1,100,"%","尾音时长","调低后节奏更清楚，调高后余音更长"),

        BENDS("bends",0,8,1,4," 次","绕行转折数","每条绕行声路最多拐几次。穿过楼板开口通常需两次，阶梯外墙可能更多。0 关闭绕行"),
        HORIZONTAL("horizontalSearch",1,48,1,32," 格","横向绕行范围","沿楼板或厚墙表面，向每侧寻找外沿的最远距离"),
        VERTICAL("verticalSearch",1,24,1,6," 格","纵向绕行范围","沿厚墙上下寻找外沿的最远距离"),
        RIM_ATTEMPTS("rimAttempts",1,8,1,4," 次","外沿尝试次数","每个方向最多检查几条外沿路线。遇到中间挑出的阳台时可调高"),
        OPENING_RANGE("openingRange",1,16,1,6," 格","开口横向范围","在遮挡面上沿水平方向寻找门洞和开口的距离"),
        OPENING_HEIGHT("openingHeight",1,12,1,2," 格","开口纵向范围","沿墙面上下寻找高窗和低矮开口的距离"),
        SHAFT_RANGE("shaftRange",1,12,1,3," 格","竖井搜索范围","在楼板上查找斜向偏移的楼梯口或竖井，每条水平轴单独计距"),
        OPENING_CHECKS("openingChecks",0,16,1,4," 个","偏移开口数","最多补查几个偏离轴线的开口。0 只查轴线和外沿"),

        PATH_LENGTH("pathLength",12,128,1,94," 格","反射总声程","一条共享射线所有反射段的累计长度上限。先到达次数或距离上限就停止"),
        EXTRA_DISTANCE("extraDistance",1,71,1,71," 格","额外声程","实际绕行或反射路线比直线最多多走多远。每格约增加 2.9 毫秒延时"),
        CONNECTIONS("connections",0,16,1,3," 次","常规连接次数","已有直达、绕行或镜面反射时，最多再从共享反射点向声源探测几次"),
        BLOCKED_CONNECTIONS("blockedConnections",0,24,1,8," 次","遮挡连接次数","只剩隔墙声时，最多从共享反射点向声源探测几次"),
        MIN_ENERGY("minEnergy",1,50,1,9,"%","反射能量门槛","剩余能量低于此值的采样点不再尝试连接声源。降低可保留较弱的反射"),
        SCATTER("scatter",0,125,1,100,"%","表面散射","按材质粗糙度调整反弹方向的分散程度。0 使用镜面方向"),
        AIR_ABSORPTION("airAbsorption",0,200,1,100,"%","空气高频吸收","反射声在空气中传播越远，高频损失越多。0 仅保留材质和介质的影响"),
        EARLY_PATHS("earlyPaths",1,4,1,4," 路","早期反射声路","最多保留几路独立的早期反射。地面或绕行的首路另计，与每条射线的反射次数独立"),

        WALL_HIGH("wallHigh",0,200,1,100,"%","隔墙高频衰减","单独调整实体墙对高频的削弱程度，保留直达声的音量和水下滤波"),
        EDGE_TONE("edgeTone",25,175,1,100,"%","绕行明亮度","调整绕过障碍后的高频截止点，数值越低声音越闷"),
        EARLY_GAIN("earlyGain",0,125,1,100,"%","早期反射音量","单独调节早期反射，不改变直达声、绕行声和扩散尾音的音量"),
        EARLY_TONE("earlyTone",25,175,1,100,"%","反射明亮度","调节早期反射的高频截止点。与绕行声合并时按各自能量混合"),
        TAIL_GAIN("tailGain",0,150,1,100,"%","尾音音量","单独调节扩散尾音。设为 0 仍保留最先到达的反射"),
        TAIL_TONE("tailTone",25,175,1,100,"%","尾音明亮度","调节混响尾音的高频截止点，数值越低越柔和"),
        PRE_DELAY("preDelay",0,200,1,100,"%","尾音预延时","按比例调节尾音开始前的间隔。遮挡产生的额外传播时间仍会保留"),
        LATE_START("lateStart",10,100,1,42," ms","大厅扩散起点","音乐厅里超过这个延时的独立反射会逐渐融入尾音，降低可减少重复感");

        final String key,unit,label,help;
        final int min,max,step,normal;
        Parameter(String key,int min,int max,int step,int normal,String unit,String label,String help) {
            this.key=key;this.min=min;this.max=max;this.step=step;this.normal=normal;
            this.unit=unit;this.label=label;this.help=help+"\n范围 "+min+"–"+max+unit;
        }
        int snap(int value) {
            return min+((Math.clamp(value,min,max)-min+step/2)/step)*step;
        }
    }
    enum Section {
        BASIC("常用参数",RAYS,BOUNCES,RANGE,ADAPTATION,OCCLUSION,DIFFRACTION,REFLECTIONS,DECAY),
        EDGES("绕行与转折",BENDS,HORIZONTAL,VERTICAL,RIM_ATTEMPTS,OPENING_RANGE,OPENING_HEIGHT,SHAFT_RANGE,OPENING_CHECKS),
        RETURNS("反射采样",PATH_LENGTH,EXTRA_DISTANCE,CONNECTIONS,BLOCKED_CONNECTIONS,MIN_ENERGY,SCATTER,AIR_ABSORPTION,EARLY_PATHS),
        REVERB("混响细节",WALL_HIGH,EDGE_TONE,EARLY_GAIN,EARLY_TONE,TAIL_GAIN,TAIL_TONE,PRE_DELAY,LATE_START);

        final String label;
        final Parameter[] rows;
        Section(String label,Parameter... rows) {this.label=label;this.rows=rows;}
    }
    enum Quality {
        // Increase tracing effort only. The same room retains the listener's reference mix.
        ECO("节能",12,1,24,2,48,1,3),
        LOW("低",18,2,36,3,70,2,5),
        MEDIUM("中",RAYS.normal,BOUNCES.normal,RANGE.normal,BENDS.normal,PATH_LENGTH.normal,CONNECTIONS.normal,BLOCKED_CONNECTIONS.normal),
        HIGH("高",36,5,56,6,110,5,12),
        ULTRA("极致",48,8,64,8,128,8,16);

        final String label;
        final int rays,bounces,range,bends,pathLength,connections,blockedConnections;
        Quality(String label,int rays,int bounces,int range,int bends,int pathLength,int connections,int blockedConnections) {
            this.label=label;this.rays=rays;this.bounces=bounces;this.range=range;
            this.bends=bends;this.pathLength=pathLength;this.connections=connections;this.blockedConnections=blockedConnections;
        }
        // Tracing runs on the client tick. Keep the two deepest sweeps for
        // desktop JVMs with headroom, respecting caps applied by the launcher.
        static Quality recommend(boolean phone,int processors,long heapMiB) {
            if (processors<=2 || heapMiB<1024 || phone && heapMiB<1536) return ECO;
            if (processors<4 || heapMiB<2048 || phone && (processors<8 || heapMiB<3072)) return LOW;
            if (phone || processors<10 || heapMiB<4096) return MEDIUM;
            if (processors<16 || heapMiB<8192) return HIGH;
            return ULTRA;
        }
    }

    static final Quality RECOMMENDED=Quality.recommend(ClientPlatform.ANDROID,
        Runtime.getRuntime().availableProcessors(),Runtime.getRuntime().maxMemory()>>20);
    // Unit/geometry fixtures have a reproducible reference. Real preferences
    // use AUTO and resolve it again on launch, even on a different device.
    static final AcousticSettings DEFAULT=new AcousticSettings(Quality.MEDIUM,false,null);
    static final AcousticSettings AUTO=new AcousticSettings(RECOMMENDED,true,null);
    final Quality quality;
    final boolean automatic;
    private final int[] values,remembered;
    private AcousticSettings(Quality q,boolean automatic,int[] remembered) {
        this.quality=q;this.automatic=automatic;this.remembered=remembered;
        var parameters=Parameter.values();
        values=new int[parameters.length];
        for (var p:parameters) values[p.ordinal()]=p.normal;
        values[RAYS.ordinal()]=q.rays;
        values[BOUNCES.ordinal()]=q.bounces;
        values[RANGE.ordinal()]=q.range;
        values[BENDS.ordinal()]=q.bends;
        values[RIM_ATTEMPTS.ordinal()]=q.bends;
        values[OPENING_CHECKS.ordinal()]=q.bends;
        values[PATH_LENGTH.ordinal()]=q.pathLength;
        values[CONNECTIONS.ordinal()]=q.connections;
        values[BLOCKED_CONNECTIONS.ordinal()]=q.blockedConnections;
    }
    private AcousticSettings(int[] values) {
        quality=null;automatic=false;this.values=values;remembered=values;
    }
    String preset() {return automatic?"AUTO":quality==null?"CUSTOM":quality.name();}
    String label() {return quality==null?"自定义":automatic?"自动 · "+quality.label:quality.label;}
    int get(Parameter p) {return values[p.ordinal()];}
    float factor(Parameter p) {return get(p)*.01f;}
    AcousticSettings with(Parameter p,int value) {
        int next=p.snap(value);
        if (next==get(p)) return this;
        var copy=values.clone();
        copy[p.ordinal()]=next;
        return new AcousticSettings(copy);
    }
    AcousticSettings with(Quality q) {
        return !automatic && quality==q?this:new AcousticSettings(q,false,remembered);
    }
    AcousticSettings followDevice() {
        return automatic?this:remembered==null?AUTO:new AcousticSettings(RECOMMENDED,true,remembered);
    }
    boolean hasCustom() {return remembered!=null;}
    AcousticSettings recall() {
        return quality==null || remembered==null?this:new AcousticSettings(remembered);
    }
    boolean sameSampling(AcousticSettings other) {
        return get(RAYS)==other.get(RAYS) && get(BOUNCES)==other.get(BOUNCES) && get(RANGE)==other.get(RANGE)
            && get(PATH_LENGTH)==other.get(PATH_LENGTH) && get(SCATTER)==other.get(SCATTER)
            && get(AIR_ABSORPTION)==other.get(AIR_ABSORPTION);
    }

    // A preset is stored by name so it can be selected in a text editor and
    // AUTO can follow the device. Explicit numeric overrides are custom.
    static final class Json implements JsonSerializer<AcousticSettings>, JsonDeserializer<AcousticSettings> {
        private static void write(JsonObject object,int[] values) {
            for (var p:Parameter.values()) object.addProperty(p.key,values[p.ordinal()]);
        }
        @Override public JsonElement serialize(AcousticSettings s,Type type,JsonSerializationContext context) {
            var object=new JsonObject();
            object.addProperty("preset",s.preset());
            if (s.quality==null) write(object,s.values);
            else if (s.hasCustom()) {
                var custom=new JsonObject();
                write(custom,s.remembered);
                object.add("custom",custom);
            }
            return object;
        }
        private static AcousticSettings overrides(JsonObject object,AcousticSettings base,boolean custom) {
            int[] edits=custom?base.values.clone():null;
            for (var p:Parameter.values()) {
                if (!(object.get(p.key) instanceof JsonPrimitive number) || !number.isNumber()) continue;
                double raw=number.getAsDouble();
                if (!Double.isFinite(raw)) continue;
                if (edits==null) edits=base.values.clone();
                edits[p.ordinal()]=p.snap((int)Math.round(Math.clamp(raw,p.min,p.max)));
            }
            return edits==null?base:new AcousticSettings(edits);
        }
        @Override public AcousticSettings deserialize(JsonElement json,Type type,JsonDeserializationContext context) {
            if (!json.isJsonObject()) return AUTO;
            var object=json.getAsJsonObject();
            String preset=object.get("preset") instanceof JsonPrimitive id && id.isString()?id.getAsString():"";
            var settings=AUTO;
            for (var q:Quality.values()) if (q.name().equalsIgnoreCase(preset)) settings=AUTO.with(q);
            if (object.get("custom") instanceof JsonObject saved) {
                var last=overrides(saved,DEFAULT,false);
                if (last.hasCustom()) settings=new AcousticSettings(settings.quality,settings.automatic,last.values);
            }
            boolean custom="CUSTOM".equalsIgnoreCase(preset);
            // Old custom files have no search controls. Give them the same
            // baseline as an old saved slot, independently of the current JVM.
            boolean legacy=preset.isEmpty() && object.has("rays") && object.has("bounces") && object.has("range");
            if (custom || legacy) settings=settings.hasCustom()?settings.recall():DEFAULT;
            return overrides(object,settings,custom);
        }
    }
}
