// Optional developer microbenchmark. Not linked to CloudVinyl and never shipped
// as an executable. Compile: cc -O3 -ffp-contract=off voxel_compare.c -lOpenCL -o compare
// Same first-hit computation on a resident voxel volume, with and without update.
#include <stdio.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
// Small subset of the OpenCL 1.2 host interface, for hosts without a development SDK.
typedef void* obj;
typedef uint32_t u32;
typedef uint64_t flags;
extern int clGetPlatformIDs(u32,obj*,u32*);
extern int clGetDeviceIDs(obj,flags,u32,obj*,u32*);
extern int clGetDeviceInfo(obj,u32,size_t,void*,size_t*);
extern obj clCreateContext(void*,u32,obj*,void*,void*,int*);
extern obj clCreateCommandQueue(obj,obj,flags,int*);
extern obj clCreateBuffer(obj,flags,size_t,void*,int*);
extern obj clCreateProgramWithSource(obj,u32,const char**,const size_t*,int*);
extern int clBuildProgram(obj,u32,obj*,const char*,void*,void*);
extern int clGetProgramBuildInfo(obj,obj,u32,size_t,void*,size_t*);
extern obj clCreateKernel(obj,const char*,int*);
extern int clSetKernelArg(obj,u32,size_t,const void*);
extern int clEnqueueNDRangeKernel(obj,obj,u32,const size_t*,const size_t*,const size_t*,u32,void*,void*);
extern int clEnqueueWriteBuffer(obj,obj,u32,size_t,size_t,const void*,u32,void*,void*);
extern int clEnqueueReadBuffer(obj,obj,u32,size_t,size_t,void*,u32,void*,void*);
extern int clReleaseMemObject(obj),clReleaseKernel(obj),clReleaseProgram(obj),clReleaseCommandQueue(obj),clReleaseContext(obj);
#define TEST(expr) do {int status=(expr); if(status) {fprintf(stderr,"OpenCL status %d at %d\n",status,__LINE__); exit(1);}} while(0)
#define DDA \
 int x=32,y=11,z=32; \
 float dx=rays[i*3],dy=rays[i*3+1],dz=rays[i*3+2]; \
 int sx=dx<0?-1:1, sy=dy<0?-1:1, sz=dz<0?-1:1; \
 float rx=(float)sx/dx,ry=(float)sy/dy,rz=(float)sz/dz; \
 float tx=rx*.5f,ty=ry*.5f,tz=rz*.5f; \
 for(int t=0;t<96;t++){ \
    int index=x+64*(y+32*z); \
    if(blocks[index]) {out[i]=index;break;} \
    if(tx<=ty && tx<=tz) {x+=sx;tx+=rx;} \
    else if(ty<=tz) {y+=sy;ty+=ry;} \
    else {z+=sz;tz+=rz;} \
 }
#define QUOTE2(...) #__VA_ARGS__
#define QUOTE(...) QUOTE2(__VA_ARGS__)
static const char *program="__kernel void cast(__global const uchar *blocks,__global const float *rays,__global int *out) {int i=get_global_id(0);" QUOTE(DDA) "}";
enum { CAPACITY=2048, RUNS=121 };
static unsigned char blocks[64*32*64];
static float rays[CAPACITY*3];
static int verify[CAPACITY],actual[CAPACITY];
static volatile int guard;
static long long nano(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return (long long)t.tv_sec*1000000000LL+t.tv_nsec;}
static int cmp(const void *a,const void *b){long long d=*(const long long*)a-*(const long long*)b;return (d>0)-(d<0);}
__attribute__((noinline)) static void cpu(int n,int *out) {for(int i=0;i<n;i++){ DDA }}
int main(void){
    obj ids[16],gpu=0;
    u32 count;
    TEST(clGetPlatformIDs(16,ids,&count));
    for(unsigned i=0;i<count && i<16;i++) if(!clGetDeviceIDs(ids[i],4,1,&gpu,0)) break;
    if(!gpu) return 2;
    char name[256]={0};
    TEST(clGetDeviceInfo(gpu,0x102b,sizeof name,name,0));
    int err;
    obj context=clCreateContext(0,1,&gpu,0,0,&err);TEST(err);
    obj queue=clCreateCommandQueue(context,gpu,0,&err);TEST(err);
    obj source=clCreateProgramWithSource(context,1,&program,0,&err);TEST(err);
    err=clBuildProgram(source,1,&gpu,"-cl-std=CL1.2",0,0);
    if(err){char log[4096]={0};clGetProgramBuildInfo(source,gpu,0x1183,sizeof log,log,0);fprintf(stderr,"%s\n",log);return 3;}
    obj kernel=clCreateKernel(source,"cast",&err);TEST(err);
    obj grid=clCreateBuffer(context,4,sizeof blocks,0,&err);TEST(err);
    obj lines=clCreateBuffer(context,4,sizeof rays,0,&err);TEST(err);
    obj output=clCreateBuffer(context,2,sizeof actual,0,&err);TEST(err);
    TEST(clSetKernelArg(kernel,0,sizeof grid,&grid));TEST(clSetKernelArg(kernel,1,sizeof lines,&lines));TEST(clSetKernelArg(kernel,2,sizeof output,&output));
    for(int z=0;z<64;z++)for(int y=0;y<32;y++)for(int x=0;x<64;x++)
        blocks[x+64*(y+32*z)]=!x || !y || !z || x==63 || y==31 || z==63 || (x==42 && z%8==2) || (z==25 && y>16);
    uint32_t seed=11655;
    for(int i=0;i<3*CAPACITY;i++) {seed=1664525*seed+1013904223; rays[i]=((int)(seed>>8)-8388608+.5f)/8388608.0f;}
    TEST(clEnqueueWriteBuffer(queue,grid,1,0,sizeof blocks,blocks,0,0,0));
    printf("{\"device\":\"%s\",\"gridBytes\":%zu,\"samples\":%d,\"unit\":\"us\",\"tests\":[",name,sizeof blocks,RUNS);
    size_t sizes[]={4,24,84,256,1024,2048};
    for (int k=0;k<6;k++){
        size_t n=sizes[k];cpu(n,verify);
        printf("%s{\"rays\":%zu",k?",":"",n);
        for(int mode=0;mode<3;mode++){
            long long durations[RUNS];
            for(int j=-12;j<RUNS;j++){
                long long start=nano();
                if(mode==0)cpu(n,actual);
                else {
                    if(mode==2)TEST(clEnqueueWriteBuffer(queue,grid,0,0,sizeof blocks,blocks,0,0,0));
                    TEST(clEnqueueWriteBuffer(queue,lines,0,0,n*12,rays,0,0,0));
                    TEST(clEnqueueNDRangeKernel(queue,kernel,1,0,&n,0,0,0,0));
                    TEST(clEnqueueReadBuffer(queue,output,1,0,n*4,actual,0,0,0));
                }
                if(j>=0)durations[j]=nano()-start;
                guard^=actual[(j+12)%n];
                if(memcmp(actual,verify,n*4)){fprintf(stderr,"Different hit cell\n");return 6;}
            }
            qsort(durations,RUNS,sizeof *durations,cmp);
            printf(",\"%s\":{\"median\":%.3f,\"p95\":%.3f}",mode==0?"cpu":mode==1?"resident":"updated",durations[60]*.001,durations[114]*.001);
        }
        printf("}");fflush(stdout);
    }
    printf("],\"result\":\"pass\"}\n");
    clReleaseMemObject(output);clReleaseMemObject(lines);clReleaseMemObject(grid);clReleaseKernel(kernel);clReleaseProgram(source);
    clReleaseCommandQueue(queue);clReleaseContext(context);return 0;
}
