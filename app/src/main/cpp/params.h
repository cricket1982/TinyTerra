// TinyTerra - parameter table (single source of truth; the app reads it over JNI)
#pragma once
#include <cmath>
#include <string>
#include <vector>

// Core slot fields (Core A starts at 0, Core B at 8; B_ON sits between them)
enum CoreField { CF_TYPE = 0, CF_PITCH, CF_FINE, CF_TIMBRE, CF_COLOUR, CF_SHAPE, CF_LEVEL, CF_COUNT };
constexpr int CORE_A = 0;
constexpr int B_ON = 7;
constexpr int CORE_B = 8;

enum ParamId {
    BL_MODE = 15, BL_AMT, NOISE,
    F_MODE, F_CUT, F_RES, F_TRACK, F_DRIVE,
    C_PITCH, C_FB, C_MIX,
    L_RESP, L_VEL,
    GLIDE, SPREAD, V_LEVEL,
    FG_BASE,                       // 6 function generators x 6 fields
    CH_BASE = FG_BASE + 36,        // 2 chaos sources x 3 fields
    VOICE_END = CH_BASE + 6,       // everything below is per voice and can be modulated
    G_VOICES = VOICE_END, G_MASTER,
    RM_FREQ, RM_MIX,
    DL_TIME, DL_FB, DL_WOW, DL_TONE, DL_MIX,
    RV_SIZE, RV_DAMP, RV_MIX,
    NUM_PARAMS
};
enum FgField { FG_RISE = 0, FG_FALL, FG_SUS, FG_CURVE, FG_LOOP, FG_TRACK, FG_FIELDS };
enum ChField { CH_TYPE = 0, CH_RATE, CH_CHAR, CH_FIELDS };
constexpr int NUM_FG = 6;
constexpr int NUM_CHAOS = 2;
inline int fgParam(int i, int f) { return FG_BASE + i * FG_FIELDS + f; }
inline int chParam(int i, int f) { return CH_BASE + i * CH_FIELDS + f; }

// modulation sources
enum Source {
    S_OFF = 0, S_FG1, S_FG2, S_FG3, S_FG4, S_FG5, S_FG6, S_CH1, S_CH2,
    S_X, S_Y, S_PRESS, S_VEL, S_SLIDE, S_KEY, S_TILTX, S_TILTY, S_RAND,
    S_COREA, S_COREB, S_ONE, NUM_SOURCES
};
inline const char *sourceName(int s) {
    static const char *n[NUM_SOURCES] = {"Off", "FG1 Amp", "FG2", "FG3", "FG4", "FG5", "FG6", "Chaos 1", "Chaos 2",
        "Touch X", "Touch Y", "Pressure", "Velocity", "Slide", "Key", "Tilt X", "Tilt Y", "Random",
        "Core A out", "Core B out", "One"};
    return (s >= 0 && s < NUM_SOURCES) ? n[s] : "?";
}

struct ParamDef {
    std::string name, group;
    float def;
    bool bipolar;
    std::string choices; // "a|b|c" for stepped params (value = index), empty for continuous 0..1
};

inline const std::vector<ParamDef> &paramDefs() {
    static std::vector<ParamDef> d = [] {
        std::vector<ParamDef> v(NUM_PARAMS);
        const char *cores = "FM|Folder|Wavetable|String|Formant|Chaos|Additive|Particles";
        for (int s = 0; s < 2; s++) {
            int b = s ? CORE_B : CORE_A;
            std::string g = s ? "Core B" : "Core A";
            v[b + CF_TYPE] = {"Type", g, s ? 0.f : 1.f, false, cores};
            v[b + CF_PITCH] = {"Pitch", g, 0.5f, true, ""};
            v[b + CF_FINE] = {"Fine", g, 0.5f, true, ""};
            v[b + CF_TIMBRE] = {"Timbre", g, 0.3f, false, ""};
            v[b + CF_COLOUR] = {"Colour", g, 0.5f, false, ""};
            v[b + CF_SHAPE] = {"Shape", g, 0.f, false, ""};
            v[b + CF_LEVEL] = {"Level", g, 0.8f, false, ""};
        }
        v[B_ON] = {"Core B", "Core B", 0.f, false, "Off|On"};
        v[BL_MODE] = {"Mode", "Blend", 0.f, false, "Mix|Ring|FM A>B|Fold"};
        v[BL_AMT] = {"Blend", "Blend", 0.5f, false, ""};
        v[NOISE] = {"Noise", "Blend", 0.f, false, ""};
        v[F_MODE] = {"LP-BP-HP", "Filter", 0.f, false, ""};
        v[F_CUT] = {"Cutoff", "Filter", 0.75f, false, ""};
        v[F_RES] = {"Reso", "Filter", 0.2f, false, ""};
        v[F_TRACK] = {"Key trk", "Filter", 0.75f, true, ""};
        v[F_DRIVE] = {"Drive", "Filter", 0.f, false, ""};
        v[C_PITCH] = {"Comb pitch", "Comb", 0.5f, true, ""};
        v[C_FB] = {"Comb fb", "Comb", 0.75f, true, ""};
        v[C_MIX] = {"Comb mix", "Comb", 0.f, false, ""};
        v[L_RESP] = {"LPG", "Amp", 0.5f, false, ""};
        v[L_VEL] = {"Vel amt", "Amp", 0.7f, false, ""};
        v[GLIDE] = {"Glide", "Voice", 0.f, false, ""};
        v[SPREAD] = {"Spread", "Voice", 0.3f, false, ""};
        v[V_LEVEL] = {"Level", "Voice", 0.7f, false, ""};
        for (int i = 0; i < NUM_FG; i++) {
            std::string g = "FG" + std::to_string(i + 1);
            bool lfo = (i == 2 || i == 3);
            v[fgParam(i, FG_RISE)] = {"Rise", g, i == 0 ? 0.31f : (lfo ? 0.72f : 0.4f), false, ""};
            v[fgParam(i, FG_FALL)] = {"Fall", g, i == 0 ? 0.66f : (lfo ? 0.72f : 0.6f), false, ""};
            v[fgParam(i, FG_SUS)] = {"Sustain", g, i == 0 ? 0.75f : (lfo ? 0.f : 0.2f), false, ""};
            v[fgParam(i, FG_CURVE)] = {"Curve", g, 0.5f, true, ""};
            v[fgParam(i, FG_LOOP)] = {"Loop", g, lfo ? 2.f : 0.f, false, "Off|Gated|Free"};
            v[fgParam(i, FG_TRACK)] = {"Key trk", g, 0.f, false, ""};
        }
        for (int i = 0; i < NUM_CHAOS; i++) {
            std::string g = "Chaos " + std::to_string(i + 1);
            v[chParam(i, CH_TYPE)] = {"Type", g, i ? 2.f : 1.f, false, "S&H|Smooth|Lorenz|Logistic"};
            v[chParam(i, CH_RATE)] = {"Rate", g, 0.4f, false, ""};
            v[chParam(i, CH_CHAR)] = {"Character", g, 0.5f, false, ""};
        }
        v[G_VOICES] = {"Voices", "Global", 7.f, false, "Mono|2|3|4|5|6|7|8"};
        v[G_MASTER] = {"Master", "Global", 0.75f, false, ""};
        v[RM_FREQ] = {"Freq", "Ring", 0.5f, false, ""};
        v[RM_MIX] = {"Mix", "Ring", 0.f, false, ""};
        v[DL_TIME] = {"Time", "Delay", 0.6f, false, ""};
        v[DL_FB] = {"Feedback", "Delay", 0.4f, false, ""};
        v[DL_WOW] = {"Wow", "Delay", 0.3f, false, ""};
        v[DL_TONE] = {"Tone", "Delay", 0.6f, false, ""};
        v[DL_MIX] = {"Mix", "Delay", 0.2f, false, ""};
        v[RV_SIZE] = {"Size", "Reverb", 0.6f, false, ""};
        v[RV_DAMP] = {"Damp", "Reverb", 0.4f, false, ""};
        v[RV_MIX] = {"Mix", "Reverb", 0.25f, false, ""};
        return v;
    }();
    return d;
}

// ------------------------------------------------------------------ value mappings (normalized -> real)
inline float mapPitchSemis(float n) { return (n - 0.5f) * 96.f; }
inline float mapFineSemis(float n) { return (n - 0.5f) * 2.f; }
inline float mapFgTime(float n) { return 1e-4f * std::pow(2.f, n * 18.2f); }   // 0.1 ms .. 30 s
inline float mapChaosHz(float n) { return 0.01f * std::pow(2.f, n * 19.f); }   // 0.01 Hz .. 5 kHz
inline float mapCutoff(float n) { return 20.f * std::pow(2.f, n * 10.f); }
inline float mapRes(float n) { return 0.5f * std::pow(2.f, n * 6.f); }
inline float mapGlide(float n) { return n * n * 2.f; }
inline float mapRingHz(float n) { return std::pow(2.f, n * 11.f); }
inline float mapDelayS(float n) { return 0.01f * std::pow(2.f, n * 7.64f); }
