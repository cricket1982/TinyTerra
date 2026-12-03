// TinyTerra - human readable parameter values (shared by the app and the desktop test)
#pragma once
#include "params.h"
#include <cstdio>

inline std::string fmtTime(float s) {
    char b[32];
    if (s < 0.001f) snprintf(b, sizeof b, "%.2f ms", s * 1000.f);
    else if (s < 0.1f) snprintf(b, sizeof b, "%.1f ms", s * 1000.f);
    else if (s < 1.f) snprintf(b, sizeof b, "%.0f ms", s * 1000.f);
    else snprintf(b, sizeof b, "%.2f s", s);
    return b;
}
inline std::string fmtHz(float hz) {
    char b[32];
    if (hz < 1.f) snprintf(b, sizeof b, "%.3f Hz", hz);
    else if (hz < 100.f) snprintf(b, sizeof b, "%.2f Hz", hz);
    else if (hz < 1000.f) snprintf(b, sizeof b, "%.0f Hz", hz);
    else snprintf(b, sizeof b, "%.2f kHz", hz / 1000.f);
    return b;
}

inline std::string paramText(int id, float v) {
    const auto &defs = paramDefs();
    if (id < 0 || id >= NUM_PARAMS) return "";
    const ParamDef &d = defs[id];
    char b[48];
    if (!d.choices.empty()) {
        int idx = (int)v, k = 0;
        size_t st = 0;
        while (true) {
            size_t e = d.choices.find('|', st);
            if (k == idx) return d.choices.substr(st, e == std::string::npos ? std::string::npos : e - st);
            if (e == std::string::npos) return "?";
            st = e + 1; k++;
        }
    }
    int core = id < B_ON ? id - CORE_A : (id >= CORE_B && id < CORE_B + CF_COUNT ? id - CORE_B : -1);
    if (core == CF_PITCH || id == C_PITCH) { float s = mapPitchSemis(v); snprintf(b, sizeof b, std::fabs(s - std::round(s)) < 0.01f ? "%+.0f st" : "%+.2f st", s); return b; }
    if (core == CF_FINE) { snprintf(b, sizeof b, "%+.0f ct", mapFineSemis(v) * 100.f); return b; }
    if (id >= FG_BASE && id < CH_BASE) {
        int f = (id - FG_BASE) % FG_FIELDS;
        if (f == FG_RISE || f == FG_FALL) return fmtTime(mapFgTime(v));
        if (f == FG_CURVE) { float c = (v - 0.5f) * 2.f; return c > 0.02f ? "log " + std::to_string((int)(c * 100)) : c < -0.02f ? "exp " + std::to_string((int)(-c * 100)) : "linear"; }
    }
    if (id >= CH_BASE && id < VOICE_END && (id - CH_BASE) % CH_FIELDS == CH_RATE) return fmtHz(mapChaosHz(v));
    switch (id) {
    case F_CUT: return fmtHz(mapCutoff(v));
    case F_RES: snprintf(b, sizeof b, "Q %.1f", mapRes(v)); return b;
    case F_MODE: return v < 0.15f ? "LP" : v < 0.4f ? "LP>BP" : v < 0.6f ? "BP" : v < 0.85f ? "BP>HP" : "HP";
    case GLIDE: return v <= 0.0005f ? "off" : fmtTime(mapGlide(v));
    case RM_FREQ: return fmtHz(mapRingHz(v));
    case DL_TIME: return fmtTime(mapDelayS(v));
    case DL_TONE: return fmtHz(500.f * std::pow(2.f, v * 5.3f));
    default: break;
    }
    if (d.bipolar) { snprintf(b, sizeof b, "%+.0f%%", (v - 0.5f) * 200.f); return b; }
    snprintf(b, sizeof b, "%.0f%%", v * 100.f);
    return b;
}
