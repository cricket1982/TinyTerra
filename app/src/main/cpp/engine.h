// TinyTerra - synth engine
#pragma once
#include "params.h"
#include "cores.h"
#include "modsrc.h"
#include "fx.h"
#include <atomic>
#include <memory>
#include <mutex>

constexpr int MAX_VOICES = 8;
constexpr int NUM_SLOTS = 16;
constexpr int SUB = 32;          // control sub-block (base params, matrix routing, choices)
constexpr int MONO_STACK = 10;

struct Event {
    enum { ON, MOVE, OFF, PANIC };
    int type, id;
    float pitch, vel, x, y, z, slide;
};

struct Slot { int src = 0, via = 0, dst = -1; float amt = 0; };

struct Voice {
    bool active = false, gate = false;
    int touchId = -1;
    uint64_t age = 0;
    float pitchTarget = 60, pitchCur = 60, glideC = 1, cGlide = -1;
    float tx = 0.5f, ty = 0.5f, tz = 0.f, tvel = 0.8f, tslide = 0.f;
    float sx = 0.5f, sy = 0.5f, sz = 0.f, svel = 0.8f, sslide = 0.f;
    float rnd = 0, panL = 0.7f, panR = 0.7f;
    float src[NUM_SOURCES] = {0};
    float eff[VOICE_END] = {0};
    float mod[VOICE_END] = {0};
    FuncGen fg[NUM_FG];
    Chaos ch[NUM_CHAOS];
    Core core[2];
    float coreOut[2] = {0, 0};
    int coreType[2] = {-1, -1};
    SVF filt;
    float fcCache = -1, fqCache = -1;
    float comb[4096];
    int cw = 0;
    float vac = 0, lpg1 = 0, lpg2 = 0;
    float dcX = 0, dcY = 0;
    Rng rng;
};

class Engine {
public:
    explicit Engine(float sampleRate);
    void setSampleRate(float s);
    void process(float *out, int frames);   // interleaved stereo

    // --- called from the UI thread
    void setParam(int id, float v) { if (id >= 0 && id < NUM_PARAMS) target[id].store(v, std::memory_order_relaxed); }
    void setSlot(int i, int src, int via, int dst, float amt);
    void noteOn(int id, float pitch, float vel, float x, float y, float z) { push({Event::ON, id, pitch, vel, x, y, z, 0}); }
    void touch(int id, float pitch, float vel, float x, float y, float z, float slide) { push({Event::MOVE, id, pitch, vel, x, y, z, slide}); }
    void noteOff(int id) { push({Event::OFF, id, 0, 0, 0, 0, 0, 0}); }
    void panic() { push({Event::PANIC, 0, 0, 0, 0, 0, 0, 0}); }
    void setTilt(float x, float y) { tiltX.store(x, std::memory_order_relaxed); tiltY.store(y, std::memory_order_relaxed); }
    // [0] cpu load 0..1  [1] active voices  [2] peak  [3] voice cap  [4..11] amp per voice  [12..19] pitch per voice
    void status(float *o);

    float sr;

private:
    std::atomic<float> target[NUM_PARAMS];
    float base[NUM_PARAMS];
    std::atomic<int> slotSrc[NUM_SLOTS], slotVia[NUM_SLOTS], slotDst[NUM_SLOTS];
    std::atomic<float> slotAmt[NUM_SLOTS];
    Slot slots[NUM_SLOTS];
    int nActive = 0;
    Slot active[NUM_SLOTS];
    int dests[NUM_SLOTS];
    int nDests = 0;

    std::atomic<float> tiltX{0}, tiltY{0};
    std::unique_ptr<Voice[]> voices;
    uint64_t ageCounter = 0;

    // event queue (single producer: UI thread, single consumer: audio thread)
    static constexpr int QN = 1024;
    Event queue[QN];
    std::atomic<int> qHead{0}, qTail{0};
    std::mutex pushLock;
    void push(const Event &e);

    // mono note stack
    int monoIds[MONO_STACK];
    float monoPitch[MONO_STACK];
    int monoN = 0;

    RingMod ring;
    TapeDelay delay;
    Reverb reverb;

    float touchC = 0.02f, vacAtk = 0.1f, vacDec = 0.01f, dcR = 0.995f;
    float cpuLoad = 0.f, peak = 0.f;
    int voiceCap = MAX_VOICES, lowLoadBlocks = 0;
    std::atomic<float> stCpu{0}, stPeak{0};
    std::atomic<int> stVoices{0}, stCap{MAX_VOICES};
    std::atomic<float> stAmp[MAX_VOICES], stPitch[MAX_VOICES];

    void handle(const Event &e);
    void startVoice(Voice &v, int id, const Event &e, bool legato);
    Voice *findVoice(int id);
    int maxVoices() const;
    void renderVoice(Voice &v, float *L, float *R, int n);
};
