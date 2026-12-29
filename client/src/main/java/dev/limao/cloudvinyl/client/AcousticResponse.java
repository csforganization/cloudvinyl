package dev.limao.cloudvinyl.client;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Immutable sound-type responses. The low byte of a tagged surface is an index.
 * Standalone geometric fixtures can still use an untagged reflection percentage. */
final class AcousticResponse {
    private static final AcousticResponse[] TYPES=new AcousticResponse[256];
    private static final AcousticResponse[] PERCENT=new AcousticResponse[101];
    private static final Map<String,Integer> INDEX=new HashMap<>();
    static final int WATER=254,LAVA=255;
    final float absorption,roughness,hfGain,reflection,colour;
    private AcousticResponse(float absorption,float roughness,float hfGain) {
        this.absorption=absorption;
        this.roughness=roughness;
        this.hfGain=hfGain;
        reflection=1-absorption;
        // Relative to stone, in log amplitude per metre. Only applied to the
        // transmitted spectrum. Preserve the full (0..2) return coefficient.
        colour=(float)Math.log(.8f/Math.max(.001f,hfGain));
    }
    static {
        String path="/dev/limao/cloudvinyl/acoustics/channel.csv";
        try (var input=AcousticResponse.class.getResourceAsStream(path)) {
            if (input==null) throw new FileNotFoundException(path);
            var reader=new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            for (String line;(line=reader.readLine())!=null;) {
                if (line.isBlank() || line.charAt(0)=='#') continue;
                String[] columns=line.split(",");
                int id=INDEX.size();
                if (columns.length!=4 || id>=WATER || INDEX.put(columns[0],id)!=null)
                    throw new IOException("Invalid acoustic row: "+line);
                float a=Float.parseFloat(columns[1]),r=Float.parseFloat(columns[2]),h=Float.parseFloat(columns[3]);
                if (!(a>=0 && a<=1 && r>=0 && r<=1 && h>=0 && h<=2)) throw new IOException(line);
                TYPES[id]=new AcousticResponse(a,r,h);
            }
            if (!Integer.valueOf(0).equals(INDEX.get("DEFAULT"))) throw new IOException("Missing default response");
        } catch (IOException failure) {throw new ExceptionInInitializerError(failure);}
        // The imported table contains no liquid media. A pool has a boundary
        // response as well as continuous bulk absorption in VoxelRay.
        TYPES[WATER]=new AcousticResponse(.46f,.07f,.15f);
        TYPES[LAVA]=new AcousticResponse(.79f,.48f,.04f);
        for (int i=0;i<PERCENT.length;i++) PERCENT[i]=new AcousticResponse(1-i*.01f,0,.8f);
    }
    static int count() {return INDEX.size()-1;}
    static int index(String name) {return INDEX.getOrDefault(name,0);}
    static AcousticResponse of(int surface) {
        return (surface&0x3f000000)==0?PERCENT[Math.min(100,surface&255)]:TYPES[surface&255];
    }
    static int percent(int surface) {return Math.round(of(surface).reflection*100);}
}
