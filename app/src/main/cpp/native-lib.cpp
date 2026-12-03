// TinyTerra - AAudio output + JNI bridge
#include <jni.h>
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <thread>
#include <mutex>
#include <string>
#include "engine.h"
#include "paramtext.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "TinyTerra", __VA_ARGS__)

static Engine *gEngine = nullptr;
static AAudioStream *gStream = nullptr;
static std::mutex gStreamLock;
static std::atomic<int> gSampleRate{48000};

static inline void enableFlushToZero() {
#if defined(__aarch64__)
    uint64_t fpcr;
    asm volatile("mrs %0, fpcr" : "=r"(fpcr));
    asm volatile("msr fpcr, %0" ::"r"(fpcr | (1ull << 24)));
#elif defined(__x86_64__) || defined(__i386__)
    unsigned int csr;
    asm volatile("stmxcsr %0" : "=m"(csr));
    csr |= 0x8040;
    asm volatile("ldmxcsr %0" ::"m"(csr));
#endif
}

static aaudio_data_callback_result_t dataCallback(AAudioStream *, void *, void *audioData, int32_t numFrames) {
    enableFlushToZero();
    if (gEngine) gEngine->process((float *)audioData, numFrames);
    else std::fill((float *)audioData, (float *)audioData + numFrames * 2, 0.f);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void startStream();
static void errorCallback(AAudioStream *, void *, aaudio_result_t err) {
    LOGI("AAudio error %d, restarting stream", err);
    if (err == AAUDIO_ERROR_DISCONNECTED) std::thread([] { startStream(); }).detach();
}

static void closeStream() {
    if (gStream) {
        AAudioStream_requestStop(gStream);
        AAudioStream_close(gStream);
        gStream = nullptr;
    }
}

static void startStream() {
    std::lock_guard<std::mutex> lock(gStreamLock);
    closeStream();
    AAudioStreamBuilder *b = nullptr;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_EXCLUSIVE);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_FLOAT);
    AAudioStreamBuilder_setChannelCount(b, 2);
    AAudioStreamBuilder_setDataCallback(b, dataCallback, nullptr);
    AAudioStreamBuilder_setErrorCallback(b, errorCallback, nullptr);
    aaudio_result_t r = AAudioStreamBuilder_openStream(b, &gStream);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { LOGI("openStream failed %d", r); gStream = nullptr; return; }
    int32_t sr = AAudioStream_getSampleRate(gStream);
    gSampleRate.store(sr);
    if (!gEngine) gEngine = new Engine((float)sr);
    else if ((float)sr != gEngine->sr) gEngine->setSampleRate((float)sr);
    // two bursts of buffering: low latency without crackles on most devices
    int32_t burst = AAudioStream_getFramesPerBurst(gStream);
    AAudioStream_setBufferSizeInFrames(gStream, burst * 2);
    AAudioStream_requestStart(gStream);
    LOGI("stream started: %d Hz, burst %d", sr, burst);
}

static jobjectArray toJava(JNIEnv *env, const std::vector<std::string> &v) {
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray((jsize)v.size(), sc, nullptr);
    for (size_t i = 0; i < v.size(); i++) {
        jstring s = env->NewStringUTF(v[i].c_str());
        env->SetObjectArrayElement(arr, (jsize)i, s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

#define FN(name) Java_com_tinyterra_app_Native_##name

extern "C" {

JNIEXPORT void JNICALL FN(start)(JNIEnv *, jclass) { startStream(); }
JNIEXPORT void JNICALL FN(stop)(JNIEnv *, jclass) { std::lock_guard<std::mutex> lock(gStreamLock); closeStream(); }
JNIEXPORT jint JNICALL FN(sampleRate)(JNIEnv *, jclass) { return gSampleRate.load(); }
JNIEXPORT void JNICALL FN(warmup)(JNIEnv *, jclass) { waves().build(); }

JNIEXPORT jobjectArray JNICALL FN(paramInfo)(JNIEnv *env, jclass) {
    std::vector<std::string> out;
    for (const auto &d : paramDefs())
        out.push_back(d.name + "\t" + d.group + "\t" + std::to_string(d.def) + "\t" + (d.bipolar ? "1" : "0") + "\t" + d.choices);
    return toJava(env, out);
}
JNIEXPORT jstring JNICALL FN(paramText)(JNIEnv *env, jclass, jint id, jfloat v) { return env->NewStringUTF(paramText(id, v).c_str()); }
JNIEXPORT jobjectArray JNICALL FN(sourceNames)(JNIEnv *env, jclass) {
    std::vector<std::string> out;
    for (int i = 0; i < NUM_SOURCES; i++) out.push_back(sourceName(i));
    return toJava(env, out);
}
JNIEXPORT jint JNICALL FN(voiceParamCount)(JNIEnv *, jclass) { return VOICE_END; }

JNIEXPORT void JNICALL FN(setParam)(JNIEnv *, jclass, jint id, jfloat v) { if (gEngine) gEngine->setParam(id, v); }
JNIEXPORT void JNICALL FN(setSlot)(JNIEnv *, jclass, jint i, jint src, jint via, jint dst, jfloat amt) { if (gEngine) gEngine->setSlot(i, src, via, dst, amt); }
JNIEXPORT void JNICALL FN(noteOn)(JNIEnv *, jclass, jint id, jfloat pitch, jfloat vel, jfloat x, jfloat y, jfloat z) { if (gEngine) gEngine->noteOn(id, pitch, vel, x, y, z); }
JNIEXPORT void JNICALL FN(touch)(JNIEnv *, jclass, jint id, jfloat pitch, jfloat vel, jfloat x, jfloat y, jfloat z, jfloat slide) { if (gEngine) gEngine->touch(id, pitch, vel, x, y, z, slide); }
JNIEXPORT void JNICALL FN(noteOff)(JNIEnv *, jclass, jint id) { if (gEngine) gEngine->noteOff(id); }
JNIEXPORT void JNICALL FN(panic)(JNIEnv *, jclass) { if (gEngine) gEngine->panic(); }
JNIEXPORT void JNICALL FN(setTilt)(JNIEnv *, jclass, jfloat x, jfloat y) { if (gEngine) gEngine->setTilt(x, y); }
JNIEXPORT void JNICALL FN(status)(JNIEnv *env, jclass, jfloatArray out) {
    float s[20] = {0};
    if (gEngine) gEngine->status(s);
    jsize n = std::min<jsize>(20, env->GetArrayLength(out));
    env->SetFloatArrayRegion(out, 0, n, s);
}

} // extern "C"
