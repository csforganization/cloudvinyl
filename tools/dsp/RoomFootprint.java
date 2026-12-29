package dev.limao.cloudvinyl.client;

import java.lang.reflect.Modifier;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;
import static dev.limao.cloudvinyl.client.RoomReverb.Profile;

/** Offline test of the buffers actually held by seven production effects.
 * Excludes all audio pages, decoders, object headers, native libraries and display code. */
public final class RoomFootprint {
    private static final int CHANNELS=7;
    private static final class State {
        final Set<Object> seen=Collections.newSetFromMap(new IdentityHashMap<>());
        long heap,direct;
        void add(Object value) throws Exception {
            if (value==null || !seen.add(value)) return;
            if (value instanceof float[] f) {heap+=4L*f.length;return;}
            if (value instanceof int[] i) {heap+=4L*i.length;return;}
            if (value instanceof ByteBuffer b) {
                if (!b.isDirect()) throw new AssertionError("Expected native buffer");
                direct+=b.capacity();return;
            }
            Class<?> type=value.getClass();
            if (type.isEnum() || type.isRecord()) return;
            if (type.getPackage()!=RoomEffect.class.getPackage()) throw new AssertionError(type);
            for (var f:type.getDeclaredFields()) {
                if (f.getType().isPrimitive() || Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                add(f.get(value));
            }
        }
        long total() {return heap+direct;}
        String json() {
            return "{\"arrays\":"+heap+",\"direct\":"+direct+",\"total\":"+total()+"}";
        }
    }
    private static State measure(RoomEffect[] effects) throws Exception {
        var state=new State();
        for (var e:effects) state.add(e);
        return state;
    }
    private static void expect(boolean yes,String msg) {
        if (!yes) throw new AssertionError(msg);
    }
    private static String run(int hz,int rounds,Profile[] scenes) throws Exception {
        if (scenes[0].pattern().tail()!=0 || scenes[6].space()!=RoomReverb.Space.HALL)
            throw new AssertionError("Expected outdoor and concert hall reference");
        int frames=hz/14;
        var input=new byte[CHANNELS][2*frames];
        var buffers=new ByteBuffer[2][CHANNELS];
        var engines=new RoomEffect[2][CHANNELS];
        var names=List.of("java","native");
        var records=new ArrayList<String>();
        var noise=new Random(550100L+hz);
        for (int k=0;k<2;k++) for (int i=0;i<CHANNELS;i++) {
            buffers[k][i]=ByteBuffer.allocateDirect(frames*2).order(ByteOrder.nativeOrder());
            engines[k][i]=new RoomEffect(hz);
        }
        NativeReverb.enable(true);
        String backend=NativeReverb.backend().label;
        expect(!backend.equals("Java"),"Native library unavailable");
        int pages=14*rounds*scenes.length;
        long[] outdoor=new long[2],enclosed=new long[2];
        for (int page=0;page<pages;page++) {
            int scene=page/14%scenes.length;
            for (byte[] in:input) noise.nextBytes(in);
            for (int k=0;k<2;k++) {
                NativeReverb.enable(k==1);
                for (int i=0;i<CHANNELS;i++) {
                    var dst=buffers[k][i].clear().put(input[i]);
                    expect(engines[k][i].process(dst,scenes[scene]),"Inactive effect");
                    expect(engines[k][i].backend().equals(k==0?"Java":backend),"Unexpected fallback");
                }
                if (page%14==13) {
                    State state=measure(engines[k]);
                    if (page==13) {
                        outdoor[k]=state.total();
                        records.add("\""+names.get(k)+"Open\":"+state.json());
                    } else if (page==27) {
                        enclosed[k]=state.total();
                        records.add("\""+names.get(k)+"Wet\":"+state.json());
                        expect(enclosed[k]>outdoor[k],"No late field");
                    }
                    expect(state.total()==(scene==0?outdoor:enclosed)[k],"Growing or retained delay field");
                }
            }
            for (int i=0;i<CHANNELS;i++) {
                int diff=buffers[0][i].flip().mismatch(buffers[1][i].flip());
                if (diff!=-1) throw new AssertionError("PCM "+hz+" "+page+" "+i+" "+diff);
            }
        }
        // 88 ms of live crossfade covers one full 71 ms page and a partial page.
        for (int k=0;k<2;k++) {
            NativeReverb.enable(k==0);
            for (int page=0;page<2;page++) {
                for (int i=0;i<CHANNELS;i++) {
                    var data=buffers[k][i].clear().put(input[i]);
                    expect(engines[k][i].process(data,scenes[6]),"Lost voice on transition");
                    expect(engines[k][i].backend().equals(k==0?backend:"Java"),"Switch failed");
                }
                State state=measure(engines[k]);
                if (page==0) {
                    records.add("\""+names.get(k)+"Switch\":"+state.json());
                    expect(state.total()==enclosed[0]+enclosed[1]+2L*CHANNELS*RoomReverb.frames(hz,88),
                           "Extra switching buffers");
                } else expect(state.total()==enclosed[1-k],"Unreleased fade buffers");
            }
            for (int i=0;i<CHANNELS;i++) {
                boolean active=true;
                for (int page=0;page<14 && active;page++)
                    active=engines[k][i].process(buffers[k][i].clear().put(input[i]),Profile.DRY);
                expect(!active,"Effect did not finish bypass");
                engines[k][i]=null;
            }
            expect(measure(engines[k]).total()==0,"Retained channel");
        }
        return "{\"rate\":"+hz+",\"pages\":"+pages+",\"checked\":"+(long)pages*frames*CHANNELS+
               ",\"cycles\":"+rounds+",\"seconds\":"+(pages*(long)frames/(double)hz)+","+
               String.join(",",records)+"}";
    }
    public static void main(String[] args) throws Exception {
        var scenes=Arrays.stream(args).map(PathComparison::profile).toArray(Profile[]::new);
        expect(scenes.length==10,"Ten profiles required");
        var rows=new ArrayList<String>();
        for (int hz:new int[]{44100,48000,96000,192000})
            rows.add(run(hz,hz==48000?18:3,scenes));
        NativeReverb.enable(true);
        System.out.println("{\"backend\":\""+NativeReverb.backend().label+"\",\"voices\":"+CHANNELS+
                           ",\"runs\":["+String.join(",",rows)+"]}");
    }
}
