package dev.limao.cloudvinyl.client;

import java.nio.ByteBuffer;

/**
 * One mono effect per positioned collector disc, before vanilla attenuation
 * and HRTF. A compact, immutable target crosses from the game thread. Delay
 * lines, filters and all reads of previous PCM belong to one mixer cursor.
 */
final class RoomReverb {
    enum Space {
        FIELD, FOREST, CLIFF, ROOM, HALL, CAVE, TUNNEL, WATER;
        final String key=name().toLowerCase(java.util.Locale.ROOT);
    }
    // For a common wall, mirroring the emitter adds 4*dSource*dListener
    // to the squared path length. Missing walls cannot create early echoes.
    record Walls(float east,float west,float south,float north) {
        static final Walls NONE=new Walls(0,0,0,0);
        private static float product(float a,float b) {return a*b>0?a*b:Float.POSITIVE_INFINITY;}
        float first(Walls other,float travel) {
            float d=Math.min(Math.min(product(east,other.east),product(west,other.west)),
                             Math.min(product(south,other.south),product(north,other.north)));
            return ((float)Math.sqrt(travel*travel+4*d)-travel)*2.915f;
        }
    }
    record Room(Space space,float enclosure,float reflectivity,float width,float depth,
                float height,float nearest,float walls,float floor,float ground,float foliage,Walls distances) {
        static final Room OPEN=new Room(Space.FIELD,0,0,64,64,32,32,0,1,0,0,Walls.NONE);
        // Descriptive only. Changing the name of an open space must not
        // reset a sweep or switch the listener to a different set of taps.
        String environmentKey() {
            if (space==Space.CLIFF) {
                if (enclosure>0) return walls<.35f?"shelter":"gallery";
                boolean acrossX=distances.east>0 && distances.west>0;
                boolean acrossZ=distances.north>0 && distances.south>0;
                if (acrossX && acrossZ) return "courtyard";
                if (acrossX || acrossZ) return "alley";
            }
            if (space==Space.ROOM && height>=Math.max(8,width*1.6f)) return "shaft";
            return space.key;
        }
    }

    // Milliseconds of additional travel relative to the direct sound.
    // The sparse returns and the diffuse field use separate energy envelopes.
    record Pattern(float a,float b,float c,float d,float e,float pre,
                   float g1,float g2,float g3,float g4,float g5,float tail) {}
    record Profile(Space space,float wet,float decaySec,float cutoffHz,float toneHz,
                   float immersion,float warmth,Pattern pattern,float directGain,float directHz) {
        Profile(Space space,float wet,float decaySec,float cutoffHz,float toneHz,
                float immersion,float warmth,Pattern pattern) {
            this(space,wet,decaySec,cutoffHz,toneHz,immersion,warmth,pattern,1,1650);
        }
        boolean active() {return wet>0 || immersion>0 || directGain!=1;}
        static final Profile DRY=new Profile(Space.FIELD,0,.2f,5000,8000,0,0,
            new Pattern(1,2,3,4,5,1,0,0,0,0,0,0));
        private static float clamp(float x) { return Math.clamp(x,0f,1f); }

        static Profile between(Room ear,Room source,double distance,boolean submerged,float strength) {
            if (!(strength>0)) return DRY;
            strength=Math.min(strength,1);
            float travel=(float)Math.clamp(distance,0,64);
            float far=travel/(travel+9);
            float hard=.80f*ear.reflectivity+.20f*source.reflectivity;
            float enclosed=.80f*ear.enclosure+.20f*source.enclosure;
            float near=.82f*ear.nearest+.18f*source.nearest;
            float travelMs=ear.distances.first(source.distances,travel);
            float size=clamp((.5f*ear.width+.25f*ear.depth+.5f*ear.height-6)/24);
            float scale=strength*(.74f+.41f*far);
            float room=(.065f+.285f*hard)*enclosed;
            if (submerged) {
                // Attenuate the treble on the direct path as well as on the
                // returns. The original signal is retained at zero strength.
                return new Profile(Space.WATER,(.18f+room*.33f)*scale,.68f+.39f*enclosed,
                    1750,1450,clamp(strength*1.33f),.11f,
                    new Pattern(3.3f,8.7f,14.3f,27.9f,46.7f,5,.36f,-.22f,.18f,.11f,-.08f,.82f));
            }
            return switch (ear.space) {
                case FIELD, FOREST, CLIFF -> {
                    // A ground bounce should get earlier as horizontal distance
                    // increases. A wall or tree line contributes a separate return.
                    float floor=4*ear.floor*source.floor;
                    float bounce=Math.clamp(((float)Math.sqrt(travel*travel+floor)-travel)*2.915f,1.2f,15);
                    float ground=.65f*ear.ground+.35f*source.ground;
                    float tree=ear.foliage;
                    float wall=clamp(ear.walls*1.5f+source.enclosure*.38f+ear.enclosure*.35f);
                    float send=.112f*(float)Math.sqrt(ground)+.19f*hard*wall+.089f*tree+.08f*source.enclosure;
                    if (send<.001f) yield DRY;
                    float delay=Math.clamp(near*5.83f,7,133);
                    boolean woods=ear.space==Space.FOREST;
                    if (woods) delay=10+tree*6;
                    float scatter=woods?.48f:wall;
                    yield new Profile(ear.space,send*scale,.23f+.59f*wall+.20f*tree,
                        woods?3250:5500,woods?3800:5600+3700*hard,0,0,
                        new Pattern(bounce,delay,delay*1.18f+4,delay*1.27f+11,delay*1.38f+15,delay*.55f,
                            (.23f+.43f*ground)*(ground>0?1:0),.57f*scatter,-.26f*scatter,.19f*scatter,-.13f*scatter,.48f*scatter));
                }
                case ROOM -> {
                    float early=Math.clamp(Math.min(travelMs,near*3.7f+.4f*ear.height),2.6f,21);
                    float gap=2+Math.min(6,ear.width*.42f);
                    yield new Profile(Space.ROOM,room*scale*1.16f,.19f+.49f*hard+size*(.31f+.70f*hard),
                        2600+5600*hard,3600+8100*hard,0,.04f,
                        new Pattern(early,early+gap,early+gap*1.76f,early+gap*2.95f,early+gap*4.23f,early*.63f,
                            .48f,-.32f,.30f,.21f,-.14f,1.14f));
                }
                case HALL -> {
                    // Closely spaced lateral returns precede a denser warm tail.
                    // Large soft-lined rooms retain their geometry but die away faster.
                    float early=Math.clamp(Math.min(9+near*1.8f,travelMs),12,28);
                    float gap=6+size*4;
                    float live=clamp((hard-.12f)/.5f);
                    // Separate the diffuse return from the early reflections.
                    // A nearby listener still hears the hall after the attack.
                    // Keep feedback losses, the dry path and OpenAL gain intact.
                    float hallSend=strength*(.92f+.30f*far)*enclosed*(.12f+.23f*live+.055f*hard);
                    float diffuse=.92f+1.62f*live;
                    yield new Profile(Space.HALL,hallSend,
                        .47f+live*(.95f+.60f*size)+.13f*hard,3800+2350*hard,
                        5100+4600*hard,0,.19f,
                        new Pattern(early,early+gap*.74f,early+gap*1.64f,early+gap*2.85f,early+gap*4.31f,early+.5f*gap,
                            .43f,.36f,-.27f,.24f,-.19f,diffuse));
                }
                case CAVE -> {
                    float early=Math.clamp(Math.min(travelMs,near*4.9f),6,48);
                    float gap=14+size*26;
                    yield new Profile(Space.CAVE,room*scale*1.38f,1.26f+1.72f*size+.19f*hard,
                        3800+1450*hard,6700+3800*hard,0,.12f,
                        new Pattern(early,early+gap,early+gap*1.57f,early+gap*2.79f,early+gap*4.05f,early+.87f*gap,
                            .39f,-.43f,.30f,.26f,-.19f,1.48f));
                }
                case TUNNEL -> {
                    float early=Math.clamp(Math.min(travelMs,near*4.5f),2.5f,12);
                    float along=Math.clamp(ear.depth*2.35f,36,87);
                    yield new Profile(Space.TUNNEL,room*scale*1.22f,.37f+hard*(.47f+along*.008f),
                        3000+3400*hard,5200+5100*hard,0,.06f,
                        new Pattern(early,early*1.76f,along,along+early*1.46f,along*2.05f,early+7,
                            .38f,-.28f,.55f,-.22f,.31f,.85f));
                }
                case WATER -> throw new IllegalArgumentException("Immersion is a listener property");
            };
        }
    }

    // Shared by the Java and SIMD processors. An arrival through an opening
    // carries its own gain with wet=1, while a direct arrival uses the room
    // send. Fade the actual gains, never two separately varying factors.
    static final class Returns {
        private final int fade;
        private int left;
        private Profile selected;
        private boolean deferred;
        float wet,tail;
        Returns(int hz) {fade=frames(hz,88);}
        boolean due() {return deferred && left==0;}
        boolean configure(Profile p) {
            wet=p.wet>0?1:0;
            tail=p.pattern.tail*p.wet;
            // A short OpenAL page may finish partway through the 88 ms
            // fade. Keep both fixed tap banks until the last audible sample
            // of the older bank. The newest target wins at the next boundary.
            deferred=p.wet>0 && selected!=null && (selected.wet!=p.wet || !selected.pattern.equals(p.pattern));
            if (selected!=null && (!deferred || left>0)) return false;
            selected=p;
            deferred=false;
            return true;
        }
        void advance(int count,boolean started) {
            if (started) left=fade;
            left=Math.max(0,left-count);
        }
    }

    // Keep two fixed delay banks for the life of a cursor. Sliding a delay
    // would pitch-shift music, allocating a bank per retarget causes churn.
    private static final class Taps {
        int a,b,c,d,e,pre;
        float g1,g2,g3,g4,g5;
        void set(int hz,Profile target) {
            var p=target.pattern;
            a=frames(hz,p.a);b=frames(hz,p.b);c=frames(hz,p.c);
            d=frames(hz,p.d);e=frames(hz,p.e);pre=frames(hz,p.pre);
            g1=p.g1*target.wet;g2=p.g2*target.wet;g3=p.g3*target.wet;
            g4=p.g4*target.wet;g5=p.g5*target.wet;
        }
        float reflection(float[] ring,int i,int mask) {
            return ring[(i-a)&mask]*g1+ring[(i-b)&mask]*g2+ring[(i-c)&mask]*g3+
                ring[(i-d)&mask]*g4+ring[(i-e)&mask]*g5;
        }
    }

    static int frames(int hz,float ms) {return Math.max(1,Math.round(hz*ms*.001f));}
    static float alpha(int hz,float cutoff) {return (float)-Math.expm1(-2*Math.PI*cutoff/hz);}

    // One coefficient layout for both processors. Delay lengths are odd so
    // that the eight feedback paths rarely reinforce at a common period.
    private static final float[] DELAY_MS={19.13f,22.43f,26.17f,29.71f,33.91f,37.37f,42.23f,47.11f,
        3.71f,5.39f,1.63f,7.13f};
    static int delay(int hz,int lane) {return frames(hz,DELAY_MS[lane])|1;}
    static int ringSize(int hz) {return Integer.highestOneBit(frames(hz,216))<<1;}
    static float loss(float seconds,float decay) {return (float)Math.pow(.001,seconds/decay);}

    private final int hz;
    private final float[] ring;
    private int cursor;
    private final float step;
    private float directGain,directPass;
    private float wet,water,low1,low2,tone,pass,tail,blend=1;
    private final Returns returns;
    private Taps current=new Taps(),previous=new Taps();
    private Profile active;
    private Field field;

    RoomReverb(int hz,Profile target) {
        this.hz=hz;
        // 216 ms maximum early return. Power-of-two indexing in the hot path.
        ring=new float[ringSize(hz)];
        // A stream can start behind a wall. Do not fade in from unoccluded PCM.
        directGain=target.directGain;
        directPass=alpha(hz,target.directHz);
        if (directGain<1) water=target.immersion;
        step=1f/frames(hz,88);
        pass=alpha(hz,target.toneHz);
        returns=new Returns(hz);
        returns.configure(target);
        tail=returns.tail;
        current.set(hz,target);
        active=target;
        if (tail>0) field=new Field(hz,target);
    }

    /** Process just the written prefix. Release an inaudible filter after fading to bypass. */
    boolean process(ByteBuffer pcm,Profile target) {
        if (!target.active() && wet==0 && water==0 && directGain==1) return false;
        boolean changed=false;
        if (!active.equals(target) || returns.due()) {
            changed=returns.configure(target);
            if (changed) {
                var swap=previous;previous=current;current=swap;
                current.set(hz,target);
                blend=0;
            }
            if (field==null && returns.tail>0) field=new Field(hz,target);
            if (field!=null && target.wet>0) field.configure(target);
            active=target;
        }
        final int mask=ring.length-1;
        final float aimPass=alpha(hz,target.toneHz);
        final float aimDirect=alpha(hz,target.directHz);
        final float slew=step*4;
        final float aimWet=returns.wet,aimTail=returns.tail;
        final boolean sealed=wet==0 && target.wet==0;
        returns.advance(pcm.position()/2,changed);
        for (int i=0,end=pcm.position()-1;i<end;i+=2) {
            water+=(target.immersion-water)*slew;
            directGain+=(target.directGain-directGain)*slew;
            directPass+=(aimDirect-directPass)*slew;
            int input=pcm.getShort(i);
            float direct=input;
            if (water>0) {
                low1+=(input-low1)*directPass+1e-18f;
                low2+=(low1-low2)*directPass+1e-18f;
                direct+=(low2-input)*water;
            }
            direct*=directGain;
            if (sealed) {
                // No connected return. Do not feed an inaudible delay network.
                cursor=(cursor+1)&mask;
                ring[cursor]=0;
                pcm.putShort(i,(short)Math.clamp(Math.round(direct),Short.MIN_VALUE,Short.MAX_VALUE));
                continue;
            }
            wet+=(aimWet-wet)*slew;
            pass+=(aimPass-pass)*slew;
            tail+=(aimTail-tail)*slew;
            tone+=(input-tone)*pass+1e-18f;
            cursor=(cursor+1)&mask;
            ring[cursor]=tone;
            float early=current.reflection(ring,cursor,mask);
            float send=ring[(cursor-current.pre)&mask];
            if (blend<1) {
                float old=previous.reflection(ring,cursor,mask);
                early=old+(early-old)*blend;
                float prior=ring[(cursor-previous.pre)&mask];
                send=prior+(send-prior)*blend;
                blend+=step;
            }
            float late=field==null?0:field.next(send)*tail;
            int mixed=Math.round(direct+wet*(early+late));
            pcm.putShort(i,(short)Math.clamp(mixed,Short.MIN_VALUE,Short.MAX_VALUE));
        }
        if (target.immersion==0 && water<.0001f) water=low1=low2=0;
        if (aimTail==0 && tail<.0001f) { field=null;tail=0; }
        if (target.directGain==1 && directGain>.9998f) directGain=1;
        if (target.wet==0 && wet<.0001f) {wet=tone=tail=0;field=null;}
        return target.active() || wet!=0 || water!=0 || directGain!=1;
    }

    /** Decorrelate each cluster with energy-preserving Schroeder allpasses. */
    private static final class Allpass {
        final float[] line;
        final float gain;
        int i;
        Allpass(int hz,int lane,float gain) {
            line=new float[delay(hz,lane)];this.gain=gain;
        }
        float next(float in) {
            float out=line[i]-gain*in;
            line[i]=in+gain*out+1e-18f;
            if (++i==line.length) i=0;
            return out;
        }
    }

    // Orthogonal 8x8 Hadamard feedback. No oscillators, FFTs, world queries,
    // coefficient exponentials or allocations on the per-sample path.
    private static final class Field {
        final int[] offsets=new int[8];
        final float[] gains=new float[8],boost=new float[8],toGain=new float[8],toBoost=new float[8];
        final float[] tones=new float[8],bass=new float[8],x=new float[8];
        private final float[] lines;
        private int wrap(int n) {return n>=lines.length?n-lines.length:n;}
        private int offset;
        final Allpass input1,input2,output1,output2;
        final int hz;
        final float bassPass,slew;
        int ramp;
        float pass,toPass;
        Field(int hz,Profile p) {
            this.hz=hz;
            bassPass=alpha(hz,315);
            slew=16f/frames(hz,38);
            // Co-locate each set of eight reads, scatter writes to fixed
            // future offsets. No power-of-two padding on the long lines.
            lines=new float[delay(hz,7)*8];
            for (int k=0;k<8;k++) offsets[k]=delay(hz,k)*8+k;
            input1=new Allpass(hz,8,.67f);
            input2=new Allpass(hz,9,-.63f);
            output1=new Allpass(hz,10,.58f);
            output2=new Allpass(hz,11,.55f);
            configure(p);
            pass=toPass;
        }
        void configure(Profile p) {
            toPass=alpha(hz,p.cutoffHz);
            for (int k=0;k<8;k++) {
                float seconds=(offsets[k]>>3)/(float)hz;
                toGain[k]=loss(seconds,p.decaySec);
                toBoost[k]=loss(seconds,p.decaySec*(1+p.warmth))-toGain[k];
                if (gains[k]==0) {gains[k]=toGain[k];boost[k]=toBoost[k];}
            }
        }
        private static final float NORM=.35355339f;
        float next(float in) {
            // Control rate of at least 500 Hz even for an 8 kHz stream.
            if ((ramp++&15)==0) {
                pass+=(toPass-pass)*slew;
                for (int k=0;k<8;k++) {
                    gains[k]+=(toGain[k]-gains[k])*slew;
                    boost[k]+=(toBoost[k]-boost[k])*slew;
                }
            }
            int pos=offset;
            offset=wrap(pos+8);
            for (int k=0;k<8;k++) {
                float hi=tones[k]+((lines[pos+k]-tones[k])*pass+1e-18f);
                float lo=bass[k]+((hi-bass[k])*bassPass+1e-18f);
                tones[k]=hi; bass[k]=lo;
                x[k]=hi*gains[k]+lo*boost[k];
            }
            float x0=x[0],x1=x[1],x2=x[2],x3=x[3],x4=x[4],x5=x[5],x6=x[6],x7=x[7];
            float u0=x0+x1,u1=x0-x1,u2=x2+x3,u3=x2-x3;
            float u4=x4+x5,u5=x4-x5,u6=x6+x7,u7=x6-x7;
            float v0=u0+u2,v1=u1+u3,v2=u0-u2,v3=u1-u3;
            float v4=u4+u6,v5=u5+u7,v6=u4-u6,v7=u5-u7;
            float excite=input2.next(input1.next(in));
            lines[wrap(pos+offsets[0])]=(v0+v4+excite)*NORM;
            lines[wrap(pos+offsets[1])]=(v1+v5+excite)*NORM;
            lines[wrap(pos+offsets[2])]=(v2+v6-excite)*NORM;
            lines[wrap(pos+offsets[3])]=(v3+v7+excite)*NORM;
            lines[wrap(pos+offsets[4])]=(v0-v4-excite)*NORM;
            lines[wrap(pos+offsets[5])]=(v1-v5-excite)*NORM;
            lines[wrap(pos+offsets[6])]=(v2-v6+excite)*NORM;
            lines[wrap(pos+offsets[7])]=(v3-v7-excite)*NORM;
            return output2.next(output1.next((u1+u2-u4+u7)*NORM));
        }
    }
}
