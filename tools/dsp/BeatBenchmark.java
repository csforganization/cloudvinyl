package dev.limao.cloudvinyl.client;

import java.util.*;

/** Transient detection on generated test signals. No music, files or device.
 * The reference is the first sample of each decaying low-frequency pulse.
 * Measure the first frame at maximum compression, including misses & extras. */
public final class BeatBenchmark {
    static final int RATE=44100;
    static final int EVENTS=36;
    record Case(String name,double bpm,double bed,double offbeat,double noise,double tick,boolean change) {}
    static final Case[] CASES={
        new Case("quiet",120,0,0,0,0,false),
        new Case("hiss",132,0,0,.023,.095,false),
        new Case("bass",128,.155,0,.006,.055,false),
        new Case("backbeat",100,.04,.16,.012,.28,false),
        new Case("syncopated",145,.092,.2,.012,.1,false),
        new Case("fast",184,.076,.09,.018,.078,false),
        new Case("slow",84,.060,.124,.015,.155,false),
        new Case("sweep",95,.099,.148,.006,.09,true),
        new Case("decelerate",165,.060,.11,.009,.08,false),
        new Case("dynamics",122,.038,.072,.006,.065,false),
        new Case("break",118,.042,.075,.01,.08,false),
        new Case("noise-only",118,.124,0,.025,.16,false)
    };
    record Result(int expected,int found,int missed,int extra,int p50,int p95,int worst) {}
    static Result measure(Case test) {
        var expected=new ArrayList<Integer>();
        double[] impulses=new double[EVENTS+1];
        double at=521.3;
        for (int i=0;i<=EVENTS;i++) {
            impulses[i]=at;
            if(i<EVENTS && kick(test,i)) expected.add((int)Math.round(at));
            double speed=test.bpm+(test.change?i*1.9:0);
            // Slow down with a few milliseconds of deterministic timing jitter.
            if (test.name.equals("decelerate")) speed-=i*2.0;
            at+=60000/speed+(test.name.equals("decelerate")?7*Math.sin(i*1.91):0);
        }
        var tracked=new ArrayList<Integer>();
        var random=new Random(7331);
        var detector=new BeatTrack();
        int n=0;
        double phase=0;
        byte[] hop=new byte[2*RATE/100];
        float max=0;
        int maxAt=0;
        for(int ms=0;ms<at+700;ms+=10) {
            for(int j=0;j<hop.length/2;j++) {
                double t=ms+j*1000.0/RATE;
                while(n<EVENTS && t>=impulses[n+1]) n++;
                double s=test.noise*(2*random.nextDouble()-1);
                phase+=Math.PI*2*(64+13*Math.sin(t*.0024))/RATE;
                s+=test.bed*Math.min(1,t/350)*Math.sin(phase);
                double a=t-impulses[n];
                if(a>=0 && n<EVENTS) {
                    // Sweep from 161 to 49 Hz with a short attack. Additional
                    // percussion in the gaps must not turn into extra kicks.
                    double period=impulses[n+1]-impulses[n];
                    if(kick(test,n)) {
                        double f=.049*a+2.24*(1-Math.exp(-a/20));
                        double gain=test.name.equals("dynamics")?.40+.21*Math.sin(n*.33):(n%5==2?.33:.49);
                        s+=gain*Math.sin(Math.PI*2*f)*Math.exp(-a/70);
                        s+=test.tick*.42*Math.exp(-a/5)*(2*random.nextDouble()-1);
                    }
                    double off=a-period*(n%2==0?.50:.588);
                    if(off>=0) s+=test.offbeat*Math.sin(.60*off)*Math.exp(-off/97);
                    double h=a%(period*.25);
                    s+=test.tick*(2*random.nextDouble()-1)*Math.exp(-h/16);
                }
                int x=(int)Math.clamp(s*32760,-32768,32767);
                hop[2*j]=(byte)x;hop[2*j+1]=(byte)(x>>8);
            }
            detector.push(ms,RATE,hop,0,hop.length/2,null,0);
            int t=ms-BeatTrack.LOOK_AHEAD;
            if (t<0) continue;
            for(int j=t;j<t+10;j+=2) {
                var env=detector.sample(j);
                if(env.squash()>max) {max=env.squash();maxAt=j;}
                if(env.squash()<.18 && max>=.32) {
                    tracked.add(maxAt);max=0;
                }
            }
        }
        int found=tracked.size(),miss=0;
        var diffs=new ArrayList<Integer>();
        for (int start:expected) {
            var nearest=tracked.stream().min(Comparator.comparingInt(t->Math.abs(t-start))).orElse(null);
            if(nearest==null || Math.abs(start-nearest)>95) {miss++;continue;}
            tracked.remove(nearest);
            diffs.add(Math.abs(nearest-start));
        }
        if (Boolean.getBoolean("verbose")) System.err.println(test.name+" extras "+tracked);
        Collections.sort(diffs);
        if (diffs.isEmpty()) diffs.add(0);
        return new Result(expected.size(),found,miss,tracked.size(),diffs.get(diffs.size()/2),
            diffs.get((int)((diffs.size()-1)*.95)),diffs.getLast());
    }
    static boolean kick(Case test,int n) {
        return !test.name.equals("noise-only") && !(test.name.equals("break") && n>=12 && n<20);
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        System.out.println("case,expected,found,missed,extra,p50_ms,p95_ms,max_ms");
        for(var scene:CASES) {
            Result r=measure(scene);
            System.out.printf("%s,%d,%d,%d,%d,%d,%d,%d%n",scene.name,r.expected,r.found,r.missed,r.extra,r.p50,r.p95,r.worst);
        }
    }
}
