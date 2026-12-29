// CloudVinyl mono room processor. Only two JNI entry points. No file, device,
// network, allocator or runtime dependencies. All memory belongs to the JVM.
#include <jni.h>
#include <stdint.h>
#if defined(__i386__) || defined(__x86_64__)
# define X86 1
# include <cpuid.h>
#endif
#ifdef _WIN32
int _fltused;
#endif
#define JNI(name) Java_dev_limao_cloudvinyl_client_NativeReverb_##name
enum { SSE2=1, AVX2=2, NEON=3, ABI=0x43560200, PARAMS=52, HEADER=512 };
static int available;

static int detect(void) {
#ifdef X86
    unsigned a,b,c,d;
    if (!__get_cpuid(1,&a,&b,&c,&d) || !(d&bit_SSE2)) return 0;
    if ((c&(bit_AVX|bit_OSXSAVE))==(bit_AVX|bit_OSXSAVE)) {
        unsigned lo,hi;
        __asm__ volatile("xgetbv" : "=a"(lo),"=d"(hi) : "c"(0));
        // Do not execute AVX on a guest without saved XMM and YMM context.
        if ((lo&6)==6 && __get_cpuid_count(7,0,&a,&b,&c,&d) && (b&bit_AVX2)) return AVX2;
    }
    return SSE2;
#elif defined(__aarch64__)
    return NEON;
#else
# error Unsupported architecture
#endif
}
JNIEXPORT jint JNICALL JNI(probe)(JNIEnv *env,jclass type) {
    int cpu=detect();
    __atomic_store_n(&available,cpu,__ATOMIC_RELEASE);
    return ABI|cpu;
}

// Unaligned 8-float loads allow use of any naturally aligned direct buffer.
// The baseline x86 and AArch64 targets lower each group to two 128-bit vectors.
typedef float Eight __attribute__((ext_vector_type(8),aligned(4)));
typedef struct {
    unsigned frames[6];
    float gain[5];
} Taps;
typedef struct {
    unsigned size,cursor;
    Taps current,previous;
    float wet,water,lo,lo2,tone,pass,tail,blend;
    float goal,immersion,alpha,decay,step;
    float directGain,toGain,directPass,toPass;
    float ring[];
} Voice;
#pragma pack(push,4)
typedef struct {
    unsigned size,index,ramp,delay[8],length[4],at[4];
    float cutoff,target,bassPass,slew;
    Eight tone,bass,gain,boost,toGain,toBoost;
    float data[];
} Field;
#pragma pack(pop)
_Static_assert(sizeof(Voice)<=HEADER && sizeof(Field)<=HEADER && _Alignof(Field)==4,"Voice buffer ABI");
_Static_assert(sizeof(jfloat)==4 && sizeof(short)==2 && sizeof(jlong)==8,"JNI scalar ABI");

static inline __attribute__((always_inline)) float reflect(const Taps *t,const float *ring,unsigned at,unsigned mask) {
    return ring[(at-t->frames[0])&mask]*t->gain[0]+ring[(at-t->frames[1])&mask]*t->gain[1]+
           ring[(at-t->frames[2])&mask]*t->gain[2]+ring[(at-t->frames[3])&mask]*t->gain[3]+
           ring[(at-t->frames[4])&mask]*t->gain[4];
}
static inline __attribute__((always_inline)) float allpass(float in,float *line,unsigned *at,unsigned size,float gain) {
    unsigned i=*at;
    float out=line[i]-gain*in;
    line[i]=in+gain*out+1e-18f;
    *at=i+1==size?0:i+1;
    return out;
}
// Flipping the sign bit implements subtraction without a vector multiply.
typedef unsigned Mask __attribute__((ext_vector_type(8)));
#define SIGN 0x80000000u
#define FLIP(v,...) __builtin_bit_cast(Eight,__builtin_bit_cast(Mask,v)^(Mask){__VA_ARGS__})
#define SHUFFLE(v,...) __builtin_shufflevector(v,v,__VA_ARGS__)
#define INLINE static inline __attribute__((always_inline))
INLINE float feedback(Field *f,float send) {
    const float norm=.35355339f;
    unsigned index=f->index,size=f->size;
    if ((f->ramp++&15)==0) {
        f->cutoff+=(f->target-f->cutoff)*f->slew;
        f->gain+=(f->toGain-f->gain)*f->slew;
        f->boost+=(f->toBoost-f->boost)*f->slew;
    }
    float *a=f->data+size*8,*b=a+f->length[0],*c=b+f->length[1],*d=c+f->length[2];
    float first=allpass(send,a,&f->at[0],f->length[0],.67f);
    float excite=allpass(first,b,&f->at[1],f->length[1],-.63f);
    Eight line;
    __builtin_memcpy(&line,f->data+index*8,sizeof(line));
    f->tone+=(line-f->tone)*f->cutoff+1e-18f;
    f->bass+=(f->tone-f->bass)*f->bassPass+1e-18f;
    Eight x=f->tone*f->gain+f->bass*f->boost;
    // The three Hadamard butterflies keep exactly the Java addition order.
    Eight u=SHUFFLE(x,0,0,2,2,4,4,6,6)+FLIP(SHUFFLE(x,1,1,3,3,5,5,7,7),0,SIGN,0,SIGN,0,SIGN,0,SIGN);
    Eight v=SHUFFLE(u,0,1,0,1,4,5,4,5)+FLIP(SHUFFLE(u,2,3,2,3,6,7,6,7),0,0,SIGN,SIGN,0,0,SIGN,SIGN);
    Eight w=SHUFFLE(v,0,1,2,3,0,1,2,3)+FLIP(SHUFFLE(v,4,5,6,7,4,5,6,7),0,0,0,0,SIGN,SIGN,SIGN,SIGN);
    Eight out=(w+(Eight){1,1,-1,1,-1,-1,1,-1}*excite)*norm;
    #pragma clang loop unroll(full)
    for (unsigned j=0;j<8;j++) {
        unsigned slot=index+f->delay[j];
        if (slot>=size) slot-=size;
        f->data[slot*8+j]=out[j];
    }
    f->index=index+1==size?0:index+1;
    float mix=allpass((u[1]+u[2]-u[4]+u[7])*norm,c,&f->at[2],f->length[2],.58f);
    return allpass(mix,d,&f->at[3],f->length[3],.55f);
}
INLINE short rounded(float value) {
    // Saturate before conversion. Match Math.round for negative ties.
    value=value<32767?value:32767;
    value=value>-32768?value:-32768;
    int base=(int)value;
    float fraction=value-base;
    return (short)(base+(fraction>=.5f)-(fraction<-.5f));
}
INLINE int mono(Voice *restrict v,Field *restrict f,short *restrict pcm,int count,int stable) {
    const unsigned mask=v->size-1;
    float speed=v->step*4;
    int sealed=v->wet==0 && v->goal==0;
    for (int i=0;i<count;i++) {
        if (!stable) {
            v->water+=(v->immersion-v->water)*speed;
            v->directGain+=(v->toGain-v->directGain)*speed;
            v->directPass+=(v->toPass-v->directPass)*speed;
        }
        float input=pcm[i],direct=input;
        if (!stable && v->water>0) {
            v->lo+=(input-v->lo)*v->directPass+1e-18f;
            v->lo2+=(v->lo-v->lo2)*v->directPass+1e-18f;
            direct+=(v->lo2-input)*v->water;
        }
        direct*=v->directGain;
        if (sealed) {
            v->cursor=(v->cursor+1)&mask;
            v->ring[v->cursor]=0;
            pcm[i]=rounded(direct);
            continue;
        }
        if (!stable) {
            v->wet+=(v->goal-v->wet)*speed;
            v->pass+=(v->alpha-v->pass)*speed;
            v->tail+=(v->decay-v->tail)*speed;
        }
        v->tone+=(input-v->tone)*v->pass+1e-18f;
        unsigned at=v->cursor=(v->cursor+1)&mask;
        v->ring[at]=v->tone;
        float early=reflect(&v->current,v->ring,at,mask);
        float send=v->ring[(at-v->current.frames[5])&mask];
        if (!stable && v->blend<1) {
            float old=reflect(&v->previous,v->ring,at,mask);
            early=old+(early-old)*v->blend;
            float prior=v->ring[(at-v->previous.frames[5])&mask];
            send=prior+(send-prior)*v->blend;
            v->blend+=v->step;
        }
        float late=f?feedback(f,send)*v->tail:0;
        pcm[i]=rounded(direct+v->wet*(early+late));
    }
    if (v->immersion==0 && v->water<.0001f) v->water=v->lo=v->lo2=0;
    if (v->decay==0 && v->tail<.0001f) {v->tail=0;f=0;}
    if (v->toGain==1 && v->directGain>.9998f) v->directGain=1;
    if (v->goal==0 && v->wet<.0001f) {v->wet=v->tone=v->tail=0;f=0;}
    if (v->goal==0 && v->wet==0 && v->immersion==0 && v->water==0 && v->toGain==1 && v->directGain==1)
        return 0;
    return f?3:1;
}


// Use the smaller steady-state loop only if the next IEEE float updates
// cannot change any coefficient. No tolerance-based early exit or fast math.
INLINE int process(Voice *restrict v,Field *restrict f,short *restrict pcm,int count) {
    float speed=v->step*4;
    if (v->directGain==v->toGain && v->directPass+(v->toPass-v->directPass)*speed==v->directPass &&
        v->blend>=1 && v->water==0 && v->immersion==0 && v->wet+(v->goal-v->wet)*speed==v->wet &&
        v->pass+(v->alpha-v->pass)*speed==v->pass && v->tail+(v->decay-v->tail)*speed==v->tail)
        return mono(v,f,pcm,count,1);
    return mono(v,f,pcm,count,0);
}
#ifdef X86
__attribute__((target("avx2"),noinline))
static int process_avx(Voice *v,Field *f,short *pcm,int count) {return process(v,f,pcm,count);}
#endif

// The JNI bridge never retains a pointer beyond a call. Java allocates zeroed
// buffers with 512 bytes of header room, with the late field allocated lazily.
static int configure(Voice *v,Field *f,const float *p) {
    for (unsigned j=0;j<PARAMS;j++)
        if (!__builtin_isfinite(p[j]) || p[j]<-65536 || p[j]>65536) return 0;
    unsigned first=v->size==0;
    if (!first && v->size!=(unsigned)(int)p[48]) return 0;
    v->size=(unsigned)(int)p[48];
    v->goal=p[0];v->immersion=p[1];v->alpha=p[2];v->decay=p[15];
    if (p[51]<0 || p[51]>1 || p[32]<0 || p[32]>1) return 0;
    v->toPass=p[32];v->step=p[34];v->toGain=p[51];
    if (first) {
        v->directGain=v->toGain;
        v->directPass=v->toPass;
        if (v->directGain<1) v->water=v->immersion;
        v->blend=1;
        v->pass=v->alpha;
        v->tail=v->decay;
    } else if (p[50]!=0) {
        v->previous=v->current;
        v->blend=0;
    }
    if (first || p[50]!=0) {
        for (unsigned j=0;j<6;j++) v->current.frames[j]=(unsigned)(int)p[4+j];
        for (unsigned j=0;j<5;j++) v->current.gain[j]=p[10+j];
    }
    if (f && (first || v->goal>0)) {
        int init=f->size==0;
        f->size=(unsigned)(int)p[49];
        f->target=p[3];f->bassPass=p[33];f->slew=p[35];
        for (unsigned j=0;j<8;j++) {
            f->delay[j]=(unsigned)(int)p[36+j];
            f->toGain[j]=p[16+j];f->toBoost[j]=p[24+j];
        }
        for (unsigned j=0;j<4;j++) f->length[j]=(unsigned)(int)p[44+j];
        if (init) {
            f->gain=f->toGain;f->boost=f->toBoost;
            f->cutoff=f->target;
        }
    }
    return 1;
}
static int valid(Voice *v,jlong capacity,Field *f,jlong bytes) {
    if (!v->size || v->size>65536 || (v->size&(v->size-1)) || HEADER+4*v->size>capacity) return 0;
    if (!f) return v->decay==0;
    if (!f->size || f->size>10000 || f->index>=f->size) return 0;
    for (unsigned i=0;i<8;i++) if (!f->delay[i] || f->delay[i]>f->size) return 0;
    unsigned count=f->size*8;
    for (unsigned i=0;i<4;i++) {
        if (f->length[i]>2048 || f->at[i]>=f->length[i]) return 0;
        count+=f->length[i];
    }
    return HEADER+4*count<=bytes;
}
JNIEXPORT jint JNICALL JNI(render)(JNIEnv *env,jclass type,jint cpu,jobject voice,jobject field,
                                  jobject block,jint count,jfloatArray change) {
    int best=__atomic_load_n(&available,__ATOMIC_ACQUIRE);
    if (!best || (cpu!=best && !(cpu==SSE2 && best==AVX2))) return -1;
    if (!voice || !block || count<0) return -1;
    jlong capacity=(*env)->GetDirectBufferCapacity(env,voice);
    jlong bytes=field?(*env)->GetDirectBufferCapacity(env,field):0;
    if (capacity<HEADER || (field && bytes<HEADER) ||
        count>(*env)->GetDirectBufferCapacity(env,block)/2) return -1;
    Voice *v=(*env)->GetDirectBufferAddress(env,voice);
    Field *f=field?(*env)->GetDirectBufferAddress(env,field):0;
    short *pcm=(*env)->GetDirectBufferAddress(env,block);
    if (!v || !pcm || (field && !f) || (((uintptr_t)v|(uintptr_t)f)&3) ||
        ((uintptr_t)pcm&1) || (void *)v==(void *)f || (void *)v==(void *)pcm || (void *)f==(void *)pcm) return -1;
    if (change) {
        if ((*env)->GetArrayLength(env,change)!=PARAMS) return -1;
        float p[PARAMS];
        (*env)->GetFloatArrayRegion(env,change,0,PARAMS,p);
        if ((*env)->ExceptionCheck(env) || !configure(v,f,p)) return -1;
    }
    if (!valid(v,capacity,f,bytes)) return -1;
    if (v->goal==0 && v->wet==0 && v->immersion==0 && v->water==0 && v->toGain==1 && v->directGain==1)
        return 0;
#ifdef X86
    if (cpu==AVX2) return process_avx(v,f,pcm,count);
#endif
    return process(v,f,pcm,count);
}
