package dev.limao.cloudvinyl.client;

import com.google.gson.*;
import com.google.gson.annotations.JsonAdapter;
import java.lang.reflect.Type;
import static dev.limao.cloudvinyl.client.AcousticSettings.Parameter.*;

/** One immutable set of local controls. Only the resulting profile reaches the mixer. */
@JsonAdapter(AcousticSettings.Json.class)
final class AcousticSettings {
    enum Parameter {
        RAYS("rays",12,48,12,24,"采样射线","每轮从听者发出的射线数，所有唱片机共用。越多越容易测到小开口"),
        BOUNCES("bounces",1,4,1,3,"反射次数","每条采样射线最多反弹几次。降低可节省计算，直达声和镜面反射仍会检查"),
        RANGE("range",12,64,2,50,"探测距离","每段采样射线的最远距离。大空间可调高，不改变唱片机的 64 格收听范围"),
        ADAPTATION("adaptation",0,100,5,65,"环境适应","根据实测的反射间距、材质和声音逸出程度调整尾音。设为 0 沿用原有房间效果"),
        OCCLUSION("occlusion",0,150,5,100,"隔墙衰减","越高，声音穿过实体后越轻、越闷。水下和树叶的滤波独立保留"),
        DIFFRACTION("diffraction",0,125,5,100,"绕行音量","调节从门洞、墙边和转角绕来的声音。设为 0 关闭绕行"),
        REFLECTIONS("reflections",0,125,5,100,"反射音量","调节墙面、地面及混响尾音的音量，不影响直达声和绕行声"),
        DECAY("decay",50,150,5,100,"尾音时长","调节混响消散的速度。调低后节奏更清楚，调高后余音更长");

        final String key,label,help;
        final int min,max,step,normal;
        Parameter(String key,int min,int max,int step,int normal,String label,String help) {
            this.key=key;this.min=min;this.max=max;this.step=step;this.normal=normal;
            this.label=label;this.help=help;
        }
        int snap(int value) {
            return min+((Math.clamp(value,min,max)-min+step/2)/step)*step;
        }
    }
    enum Quality {
        ECO("节能",12,1,24), LOW("低",12,2,36), MEDIUM("中",RAYS.normal,BOUNCES.normal,RANGE.normal),
        HIGH("高",36,3,56), ULTRA("极致",48,4,64);

        final String label;
        final int rays,bounces,range;
        Quality(String label,int rays,int bounces,int range) {
            this.label=label;this.rays=rays;this.bounces=bounces;this.range=range;
        }
        // Tracing runs on the client tick, not the graphics card. Respect the
        // resources actually available to this JVM, including launcher caps.
        static Quality recommend(boolean phone,int processors,long heapMiB) {
            if (processors<=2 || heapMiB<1024) return ECO;
            if (processors<4 || heapMiB<2048 || phone && processors<=4) return LOW;
            if (phone || processors<8 || heapMiB<4096) return MEDIUM;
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
        return get(RAYS)==other.get(RAYS) && get(BOUNCES)==other.get(BOUNCES) && get(RANGE)==other.get(RANGE);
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
            return overrides(object,custom && settings.hasCustom()?settings.recall():settings,custom);
        }
    }
}
