// Run the two exported functions of the actual distribution library using
// the five standard JNI operations it needs and a Java-generated PCM oracle.
// This exercises the binary and ABI on guest CPUs without a guest Minecraft.
#include <jni.h>
#include "vectors.h"

#ifdef _WIN32
int _fltused;
#endif
#define FN(name) Java_dev_limao_cloudvinyl_client_NativeReverb_##name
JNIIMPORT jint JNICALL FN(probe)(JNIEnv *,jclass);
JNIIMPORT jint JNICALL FN(render)(JNIEnv *,jclass,jint,jobject,jobject,jobject,jint,jfloatArray);

static unsigned voice[65536],late[65536];
static short pcm[4096];
static jlong JNICALL capacity(JNIEnv *env,jobject obj) {
    return ((void*)obj==pcm)?sizeof(pcm):sizeof(voice);
}
static void *JNICALL address(JNIEnv *env,jobject obj) {return (void*)obj;}
static jint JNICALL length(JNIEnv *env,jarray array) {return 52;}
static void JNICALL get(JNIEnv *env,jfloatArray array,jsize start,jsize len,jfloat *dst) {
    for (int i=0;i<len;i++) dst[i]=((float *)array)[start+i];
}
static jboolean JNICALL exception(JNIEnv *env) {return JNI_FALSE;}
static const struct JNINativeInterface_ table={
    .GetDirectBufferCapacity=capacity,.GetDirectBufferAddress=address,
    .GetArrayLength=length,.GetFloatArrayRegion=get,.ExceptionCheck=exception
};
static int run(void) {
    JNIEnv env=&table;
    int detected=FN(probe)(&env,0);
    if ((detected&~255)!=0x43560200) return 42;
    int mode=detected&255;
#ifdef __aarch64__
    if (mode!=3) return 43;
#elif defined(BASELINE)
    if (mode!=1) return 44;
#else
    if (mode!=2) return 45;
#endif
    unsigned seed=0x77665544;
    for (int block=0;block<16;block++) {
        for(int i=0;i<4096;i++) {
            seed=seed*1664525u+1013904223u;
            pcm[i]=(short)(seed>>16);
        }
        if (FN(render)(&env,0,mode,(jobject)voice,(jobject)late,(jobject)pcm,4096,
                       (block%4)?0:(jfloatArray)params[block/4])!=3) return 50+block;
        for (int i=0;i<4096;i++) if (pcm[i]!=expected[block][i]) return 80+block;
    }
    return 73;
}
#ifdef _WIN32
int start(void) {return run();}
#else
# if defined(__i386__) || defined(__x86_64__)
__attribute__((force_align_arg_pointer))
# endif
void _start(void) {
    int result=run();
# ifdef __aarch64__
    register long code __asm__("x0")=result;
    register long num __asm__("x8")=93;
    __asm__ volatile("svc 0"::"r"(code),"r"(num):"memory");
# elif defined(__x86_64__)
    __asm__ volatile("syscall"::"a"(60),"D"(result):"memory");
# else
    __asm__ volatile("int $0x80"::"a"(1),"b"(result):"memory");
# endif
    __builtin_unreachable();
}
#endif
