// Offline A/B benchmark only. A fixed layout lets the two kernels share every
// delay and coefficient. This independent scalar comparator is not shipped.
#include <jni.h>
#include <algorithm>
#include <cstdint>
#include <memory>
#include <vector>
#include <new>
#include <cstring>

namespace {
constexpr float tiny=1e-18f, norm=.35355339f;
struct AP {
    std::vector<float> delay;
    size_t i=0;
    float gain;
    AP(int n,float g):delay(n),gain(g) {}
    float next(float x) {
        float out=delay[i]-gain*x;
        delay[i]=x+gain*out+tiny;
        if (++i==delay.size()) i=0;
        return out;
    }
};
struct alignas(32) Eight {
    float v[8]{};
};
struct Taps {
    int frame[6]{};
    float gain[5]{};
    void set(const float* p) {
        for(int k=0;k<6;k++) frame[k]=int(p[4+k]);
        for(int k=0;k<5;k++) gain[k]=p[10+k];
    }
    float read(const float* signal,int i,int mask) const {
        return signal[(i-frame[0])&mask]*gain[0]+signal[(i-frame[1])&mask]*gain[1]+
               signal[(i-frame[2])&mask]*gain[2]+signal[(i-frame[3])&mask]*gain[3]+signal[(i-frame[4])&mask]*gain[4];
    }
};
struct Voice {
    std::vector<float> signal;
    std::vector<Eight> line;
    const int mask,wrap;
    unsigned cursor=0,index=0;
    int path[8];
    Eight tone{},bass{},gain{},boost{},toGain{},toBoost{};
    AP one,two,three,four;
    Taps current{},previous{};
    const float waterAlpha,bassAlpha,step,slew;
    float wet=0,water=0,lo=0,lo2=0,treble=0,pass,tail,cutoff,blend=1;
    float target,immersion,toneHz,decay,desiredCutoff;
    explicit Voice(const float *p)
        :signal(int(p[48])),line(int(p[49])),mask(signal.size()-1),wrap(line.size()-1),
         one(int(p[44]),.67f),two(int(p[45]),-.63f),three(int(p[46]),.58f),four(int(p[47]),.55f),
         waterAlpha(p[32]),bassAlpha(p[33]),step(p[34]),slew(p[35]),pass(p[2]),tail(p[15]),cutoff(p[3]) {
        for(int k=0;k<8;k++) path[k]=int(p[36+k]);
        set(p,false);
        gain=toGain;
        boost=toBoost;
    }
    void set(const float* p,bool transition) {
        target=p[0];immersion=p[1];toneHz=p[2];decay=p[15];desiredCutoff=p[3];
        std::memcpy(toGain.v,p+16,32);
        std::memcpy(toBoost.v,p+24,32);
        if (transition) { previous=current;blend=0; }
        current.set(p);
    }
    float field(float send) {
        if ((index&15)==0) {
            cutoff+=(desiredCutoff-cutoff)*slew;
            {
                #pragma GCC unroll 8
                for(int j=0;j<8;j++) {
                    gain.v[j]+=(toGain.v[j]-gain.v[j])*slew;
                    boost.v[j]+=(toBoost.v[j]-boost.v[j])*slew;
                }
            }
        }
        float excite=two.next(one.next(send));
        Eight out;
        float mix;
        {
            float x[8];
            #pragma GCC unroll 8
            for(int j=0;j<8;j++) {
                tone.v[j]+=(line[index].v[j]-tone.v[j])*cutoff+tiny;
                bass.v[j]+=(tone.v[j]-bass.v[j])*bassAlpha+tiny;
                x[j]=tone.v[j]*gain.v[j]+bass.v[j]*boost.v[j];
            }
            float u0=x[0]+x[1],u1=x[0]-x[1],u2=x[2]+x[3],u3=x[2]-x[3];
            float u4=x[4]+x[5],u5=x[4]-x[5],u6=x[6]+x[7],u7=x[6]-x[7];
            float v0=u0+u2,v1=u1+u3,v2=u0-u2,v3=u1-u3;
            float v4=u4+u6,v5=u5+u7,v6=u4-u6,v7=u5-u7;
            out.v[0]=(v0+v4+excite)*norm;out.v[1]=(v1+v5+excite)*norm;
            out.v[2]=(v2+v6-excite)*norm;out.v[3]=(v3+v7+excite)*norm;
            out.v[4]=(v0-v4-excite)*norm;out.v[5]=(v1-v5-excite)*norm;
            out.v[6]=(v2-v6+excite)*norm;out.v[7]=(v3-v7-excite)*norm;
            mix=(u1+u2-u4+u7)*norm;
        }
        #pragma GCC unroll 8
        for(int j=0;j<8;j++) line[(index+path[j])&wrap].v[j]=out.v[j];
        index=(index+1)&wrap;
        return four.next(three.next(mix));
    }
    void process(int16_t* data,int n) {
        const float speed=step*4;
        for(int i=0;i<n;i++) {
            wet+=(target-wet)*speed;water+=(immersion-water)*speed;
            pass+=(toneHz-pass)*speed;tail+=(decay-tail)*speed;
            float input=data[i],direct=input;
            if (water>0) {
                lo+=(input-lo)*waterAlpha+tiny;
                lo2+=(lo-lo2)*waterAlpha+tiny;
                direct+=(lo2-input)*water;
            }
            treble+=(input-treble)*pass+tiny;
            cursor=(cursor+1)&mask;
            signal[cursor]=treble;
            float early=current.read(signal.data(),cursor,mask);
            float send=signal[(cursor-current.frame[5])&mask];
            if (blend<1) {
                float old=previous.read(signal.data(),cursor,mask);
                early=old+(early-old)*blend;
                float last=signal[(cursor-previous.frame[5])&mask];
                send=last+(send-last)*blend;
                blend+=step;
            }
            float value=direct+wet*(early+field(send)*tail);
            // Math.round(float) rounds half-way toward positive infinity.
            int base=int(value);
            float fraction=value-base;
            int rounded=base+(fraction>=.5f)-(fraction<-.5f);
            data[i]=int16_t(std::clamp(rounded,-32768,32767));
        }
        if (immersion==0 && water<.0001f) water=lo=lo2=0;
    }
};
}
#define ENTRY(name) Java_dev_limao_cloudvinyl_client_NativeComparison_##name
extern "C" JNIEXPORT jlong JNICALL ENTRY(create)(JNIEnv* env,jclass,jfloatArray array) {
    if (!array || env->GetArrayLength(array)!=50) return 0;
    jfloat p[50];
    env->GetFloatArrayRegion(array,0,50,p);
    try {return reinterpret_cast<jlong>(new Voice(p));}
    catch (std::bad_alloc&) {return 0;}
}
extern "C" JNIEXPORT void JNICALL ENTRY(release)(JNIEnv*,jclass,jlong handle) {
    delete reinterpret_cast<Voice*>(handle);
}
extern "C" JNIEXPORT jboolean JNICALL ENTRY(run)(JNIEnv* env,jclass,jlong handle,jobject block,
                                               jint count,jfloatArray change) {
    auto* voice=reinterpret_cast<Voice*>(handle);
    if (!voice || !block || count<=0 || count>env->GetDirectBufferCapacity(block)/2) return false;
    auto* pcm=static_cast<int16_t*>(env->GetDirectBufferAddress(block));
    if (!pcm) return false;
    if (change) {
        jfloat p[32];
        if (env->GetArrayLength(change)!=50) return false;
        env->GetFloatArrayRegion(change,0,32,p);
        voice->set(p,true);
    }
    voice->process(pcm,count);
    return true;
}
