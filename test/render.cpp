// Desktop check: renders each core through the engine, checks for NaN/silence/clipping and times it.
#include "../app/src/main/cpp/engine.h"
#include "../app/src/main/cpp/paramtext.h"
#include <cstdio>
#include <chrono>
#include <vector>

static void wav(const char *path, const std::vector<float> &d, int sr) {
    FILE *f = fopen(path, "wb");
    int n = (int)d.size(); int bytes = n * 2;
    auto w32 = [&](int v) { fwrite(&v, 4, 1, f); };
    auto w16 = [&](short v) { fwrite(&v, 2, 1, f); };
    fwrite("RIFF", 1, 4, f); w32(36 + bytes); fwrite("WAVEfmt ", 1, 8, f); w32(16); w16(1); w16(2); w32(sr); w32(sr * 4); w16(4); w16(16);
    fwrite("data", 1, 4, f); w32(bytes);
    for (float x : d) w16((short)(std::max(-1.f, std::min(1.f, x)) * 32000));
    fclose(f);
}

int main() {
    const int sr = 48000;
    waves().build();
    const char *names[8] = {"fm", "folder", "wave", "string", "formant", "chaos", "additive", "particles"};
    int fails = 0;
    for (int core = 0; core < 8; core++) {
        for (int pass = 0; pass < 2; pass++) {   // pass 1: B on in FM mode + heavy audio-rate modulation
            Engine e(sr);
            e.setParam(CORE_A + CF_TYPE, core);
            e.setParam(L_RESP, 0.3f);
            e.setParam(DL_MIX, 0.2f); e.setParam(RV_MIX, 0.2f);
            if (pass) {
                e.setParam(B_ON, 1); e.setParam(CORE_B + CF_TYPE, (core + 3) % 8); e.setParam(BL_MODE, 2); e.setParam(BL_AMT, 0.6f);
                // FG3 audio-rate (looping, keytracked) into Core A timbre and pitch, chaos into cutoff, pressure via
                e.setParam(fgParam(2, FG_RISE), 0.08f); e.setParam(fgParam(2, FG_FALL), 0.08f); e.setParam(fgParam(2, FG_TRACK), 1.f);
                e.setSlot(0, S_FG3, 0, CORE_A + CF_TIMBRE, 0.8f);
                e.setSlot(1, S_FG3, S_PRESS, CORE_A + CF_PITCH, 0.3f);
                e.setSlot(2, S_CH2, 0, F_CUT, 0.5f);
                e.setSlot(3, S_Y, 0, CORE_A + CF_COLOUR, 1.f);
                e.setSlot(4, S_COREB, 0, F_CUT, 0.4f);
                e.setSlot(5, S_FG2, 0, CORE_A + CF_SHAPE, 0.7f);
                e.setParam(C_MIX, 0.5f);
                e.setParam(chParam(1, CH_RATE), 0.9f);
            }
            std::vector<float> out((size_t)sr * 4 * 2);
            int block = 192;
            double secs = 0;
            for (int pos = 0, blk = 0; pos < sr * 4; pos += block, blk++) {
                float t = (float)pos / sr;
                // 8 overlapping touches, staggered, released after ~2.4 s
                for (int k = 0; k < 8; k++) {
                    int onB = (int)(k * 0.12f * sr / block);
                    if (blk == onB) e.noteOn(k, 48 + k * 3, 0.5f + 0.06f * k, 0.5f, 0.3f, 0.4f);
                    if (blk > onB && blk % 4 == 0) e.touch(k, 48 + k * 3, 0.7f, 0.5f + 0.4f * std::sin(t * 3 + k), 0.5f + 0.5f * std::sin(t * 1.3f + k), 0.5f + 0.5f * std::sin(t * 2.f), 0.f);
                    if (blk == (int)(2.4f * sr / block) + k) e.noteOff(k);
                }
                auto t0 = std::chrono::steady_clock::now();
                e.process(&out[pos * 2], block);
                secs += std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
            }
            double rms = 0, pk = 0; bool nan = false;
            for (float x : out) { if (!std::isfinite(x)) nan = true; rms += x * x; pk = std::max(pk, (double)std::fabs(x)); }
            rms = std::sqrt(rms / out.size());
            float st[20]; e.status(st);
            bool bad = nan || rms < 0.005 || rms > 0.7;
            fails += bad;
            printf("%-10s %s rms %.3f peak %.3f  cpu %5.1f%% of realtime  voices at end %d %s\n", names[core], pass ? "B+mod" : "plain", rms, pk,
                   secs / 4.0 * 100.0, (int)st[1], bad ? "  <-- CHECK" : "");
            char path[64]; snprintf(path, sizeof path, "out_%s_%d.wav", names[core], pass);
            wav(path, out, sr);
        }
    }
    printf("paramText samples: %s | %s | %s | %s | %s\n", paramText(fgParam(0, FG_RISE), 0.31f).c_str(), paramText(F_CUT, 0.75f).c_str(),
           paramText(CORE_A + CF_PITCH, 0.5f + 7.f / 96.f).c_str(), paramText(chParam(0, CH_RATE), 1.f).c_str(), paramText(CORE_A, 3).c_str());
    return fails;
}
