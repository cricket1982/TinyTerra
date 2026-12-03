// TinyTerra - synth engine
#include "engine.h"
#include <chrono>

static bool gIsChoice[NUM_PARAMS];

Engine::Engine(float s) : sr(s) {
    const auto &d = paramDefs();
    for (int i = 0; i < NUM_PARAMS; i++) {
        target[i].store(d[i].def);
        base[i] = d[i].def;
        gIsChoice[i] = !d[i].choices.empty();
    }
    for (int i = 0; i < NUM_SLOTS; i++) { slotSrc[i].store(0); slotVia[i].store(0); slotDst[i].store(-1); slotAmt[i].store(0.f); }
    for (int i = 0; i < MAX_VOICES; i++) { stAmp[i].store(0.f); stPitch[i].store(0.f); }
    voices.reset(new Voice[MAX_VOICES]);
    for (int i = 0; i < MAX_VOICES; i++) {
        Voice &v = voices[i];
        v.rng = Rng(1234 + i * 7919);
        std::memset(v.comb, 0, sizeof(v.comb));
        for (int f = 0; f < NUM_FG; f++) v.fg[f].reset();
        for (int c = 0; c < NUM_CHAOS; c++) v.ch[c].reset(99 + i * 31 + c * 7);
    }
    setSampleRate(s);
}

void Engine::setSampleRate(float s) {
    sr = s;
    delay.init(sr);
    reverb.init(sr);
    touchC = smoothCoef(0.006f, sr);
    vacAtk = smoothCoef(0.004f, sr);
    vacDec = smoothCoef(0.09f, sr);
    dcR = 1.f - kTwoPi * 12.f / sr;
    for (int i = 0; i < MAX_VOICES; i++) {
        Voice &v = voices[i];
        v.coreType[0] = v.coreType[1] = -1;
        v.fcCache = -1; v.cGlide = -1;
        for (int f = 0; f < NUM_FG; f++) { v.fg[f].cRise = v.fg[f].cFall = -1; }
        for (int c = 0; c < NUM_CHAOS; c++) v.ch[c].cRate = -1;
    }
}

void Engine::setSlot(int i, int src, int via, int dst, float amt) {
    if (i < 0 || i >= NUM_SLOTS) return;
    slotSrc[i].store(src, std::memory_order_relaxed);
    slotVia[i].store(via, std::memory_order_relaxed);
    slotDst[i].store(dst, std::memory_order_relaxed);
    slotAmt[i].store(amt, std::memory_order_relaxed);
}

void Engine::push(const Event &e) {
    std::lock_guard<std::mutex> lk(pushLock);
    int h = qHead.load(std::memory_order_relaxed);
    int nx = (h + 1) % QN;
    if (nx == qTail.load(std::memory_order_acquire)) return;   // full: drop
    queue[h] = e;
    qHead.store(nx, std::memory_order_release);
}

int Engine::maxVoices() const {
    int want = (int)base[G_VOICES] + 1;
    return std::max(1, std::min(want, voiceCap));
}

Voice *Engine::findVoice(int id) {
    for (int i = 0; i < MAX_VOICES; i++)
        if (voices[i].active && voices[i].touchId == id) return &voices[i];
    return nullptr;
}

void Engine::startVoice(Voice &v, int id, const Event &e, bool legato) {
    v.touchId = id;
    v.gate = true;
    v.age = ++ageCounter;
    v.pitchTarget = e.pitch;
    v.tx = e.x; v.ty = e.y; v.tz = e.z; v.tvel = e.vel; v.tslide = 0.f;
    if (legato) return;   // mono legato: glide to the new pitch, envelopes keep going
    if (!v.active) {
        v.pitchCur = e.pitch;
        v.sx = e.x; v.sy = e.y; v.sz = e.z; v.svel = e.vel; v.sslide = 0.f;
        for (int f = 0; f < NUM_FG; f++) v.fg[f].reset();
        for (int c = 0; c < NUM_CHAOS; c++) v.ch[c].reset(v.rng.s ^ (uint32_t)(c * 977 + ageCounter));
        v.filt.reset();
        std::memset(v.comb, 0, sizeof(v.comb));
        v.vac = v.lpg1 = v.lpg2 = v.dcX = v.dcY = 0.f;
        v.coreOut[0] = v.coreOut[1] = 0.f;
    } else {
        v.pitchCur = e.pitch;   // stolen voice: jump, envelopes rise from where they are (no click)
        v.svel = e.vel;
    }
    v.rnd = v.rng.next();
    for (int f = 0; f < NUM_FG; f++) v.fg[f].trigger();
    v.core[0].strike(e.vel);
    v.core[1].strike(e.vel);
    v.active = true;
}

void Engine::handle(const Event &e) {
    switch (e.type) {
    case Event::ON: {
        int mv = maxVoices();
        if (mv == 1) {
            // mono: keep a stack of held touches so releasing one falls back to the previous note
            int k = 0;
            for (int i = 0; i < monoN; i++) if (monoIds[i] != e.id) { monoIds[k] = monoIds[i]; monoPitch[k] = monoPitch[i]; k++; }
            monoN = k;
            if (monoN == MONO_STACK) { for (int i = 1; i < MONO_STACK; i++) { monoIds[i - 1] = monoIds[i]; monoPitch[i - 1] = monoPitch[i]; } monoN--; }
            monoIds[monoN] = e.id; monoPitch[monoN] = e.pitch; monoN++;
            for (int i = 1; i < MAX_VOICES; i++) if (voices[i].active && voices[i].gate) {   // left over from poly mode
                voices[i].gate = false;
                for (int f = 0; f < NUM_FG; f++) voices[i].fg[f].release(f == 0 ? 1 : (int)base[fgParam(f, FG_LOOP)]);
            }
            Voice &v = voices[0];
            startVoice(v, e.id, e, v.active && v.gate);
        } else {
            Voice *pick = nullptr;
            for (int i = 0; i < mv && !pick; i++) if (!voices[i].active) pick = &voices[i];
            if (!pick) for (int i = 0; i < mv; i++) if (!voices[i].gate && (!pick || voices[i].age < pick->age)) pick = &voices[i];
            if (!pick) for (int i = 0; i < mv; i++) if (!pick || voices[i].age < pick->age) pick = &voices[i];
            startVoice(*pick, e.id, e, false);
        }
        break;
    }
    case Event::MOVE: {
        for (int i = 0; i < monoN; i++) if (monoIds[i] == e.id) monoPitch[i] = e.pitch;
        Voice *v = findVoice(e.id);
        if (!v) break;
        v->pitchTarget = e.pitch;
        v->tx = e.x; v->ty = e.y; v->tz = e.z; v->tvel = e.vel; v->tslide = e.slide;
        break;
    }
    case Event::OFF: {
        int k = 0;
        for (int i = 0; i < monoN; i++) if (monoIds[i] != e.id) { monoIds[k] = monoIds[i]; monoPitch[k] = monoPitch[i]; k++; }
        monoN = k;
        Voice *v = findVoice(e.id);
        if (!v) break;
        if (maxVoices() == 1 && v == &voices[0] && monoN > 0) {
            v->touchId = monoIds[monoN - 1];
            v->pitchTarget = monoPitch[monoN - 1];
            break;
        }
        v->gate = false;
        v->touchId = -1;
        for (int f = 0; f < NUM_FG; f++) {
            int loop = (int)base[fgParam(f, FG_LOOP)];
            v->fg[f].release(f == 0 && loop == 2 ? 1 : loop);   // the amp FG always ends the note
        }
        break;
    }
    case Event::PANIC:
        for (int i = 0; i < MAX_VOICES; i++) {
            Voice &v = voices[i];
            v.active = v.gate = false;
            v.touchId = -1;
            for (int f = 0; f < NUM_FG; f++) v.fg[f].reset();
        }
        monoN = 0;
        break;
    }
}

void Engine::renderVoice(Voice &v, float *L, float *R, int n) {
    std::memcpy(v.eff, base, sizeof(float) * VOICE_END);
    int typeA = (int)base[CORE_A + CF_TYPE], typeB = (int)base[CORE_B + CF_TYPE];
    if (typeA != v.coreType[0]) { v.core[0].reset(typeA, v.rng.s + 11); v.coreType[0] = typeA; }
    bool bOn = base[B_ON] > 0.5f;
    if (bOn && typeB != v.coreType[1]) { v.core[1].reset(typeB, v.rng.s + 23); v.coreType[1] = typeB; }
    int bmode = (int)base[BL_MODE];
    int loops[NUM_FG], chType[NUM_CHAOS];
    for (int f = 0; f < NUM_FG; f++) loops[f] = (int)base[fgParam(f, FG_LOOP)];
    for (int c = 0; c < NUM_CHAOS; c++) chType[c] = (int)base[chParam(c, CH_TYPE)];
    float p = clampf(v.rnd * base[SPREAD], -1.f, 1.f);
    float ang = (p + 1.f) * kPi * 0.25f;
    v.panL = std::cos(ang); v.panR = std::sin(ang);
    float tiltx = tiltX.load(std::memory_order_relaxed), tilty = tiltY.load(std::memory_order_relaxed);
    float *eff = v.eff, *mod = v.mod, *src = v.src;

    for (int i = 0; i < n; i++) {
        // ---- expression smoothing + glide
        v.sx += (v.tx - v.sx) * touchC;
        v.sy += (v.ty - v.sy) * touchC;
        v.sz += (v.tz - v.sz) * touchC;
        v.svel += (v.tvel - v.svel) * touchC;
        v.sslide += (v.tslide - v.sslide) * touchC;
        if (eff[GLIDE] != v.cGlide) {
            v.cGlide = eff[GLIDE];
            float t = mapGlide(v.cGlide);
            v.glideC = t < 0.0005f ? 1.f : smoothCoef(t, sr);
        }
        v.pitchCur += (v.pitchTarget - v.pitchCur) * v.glideC;

        // ---- sources (values from the previous sample)
        for (int f = 0; f < NUM_FG; f++) src[S_FG1 + f] = v.fg[f].out;
        src[S_CH1] = v.ch[0].out; src[S_CH2] = v.ch[1].out;
        src[S_X] = v.sx; src[S_Y] = v.sy; src[S_PRESS] = v.sz; src[S_VEL] = v.svel; src[S_SLIDE] = v.sslide;
        src[S_KEY] = (v.pitchCur - 60.f) * (1.f / 48.f);
        src[S_TILTX] = tiltx; src[S_TILTY] = tilty; src[S_RAND] = v.rnd;
        src[S_COREA] = v.coreOut[0]; src[S_COREB] = v.coreOut[1];
        src[S_ONE] = 1.f;

        // ---- modulation matrix
        if (nActive) {
            for (int s = 0; s < nActive; s++) {
                const Slot &sl = active[s];
                float val = src[sl.src] * sl.amt;
                if (sl.via) val *= src[sl.via];
                mod[sl.dst] += val;
            }
            for (int d = 0; d < nDests; d++) {
                int id = dests[d];
                eff[id] = clamp01(base[id] + mod[id]);
                mod[id] = 0.f;
            }
        }

        // ---- function generators + chaos
        float trackOct = (v.pitchCur - 60.f) * (1.f / 12.f);
        for (int f = 0; f < NUM_FG; f++) {
            const float *q = eff + fgParam(f, 0);
            v.fg[f].tick(q[FG_RISE], q[FG_FALL], q[FG_SUS], q[FG_CURVE], loops[f], q[FG_TRACK], trackOct, sr, v.gate);
        }
        for (int c = 0; c < NUM_CHAOS; c++) {
            const float *q = eff + chParam(c, 0);
            v.ch[c].tick(chType[c], q[CH_RATE], q[CH_CHAR], sr);
        }

        // ---- cores + blend
        const float *A = eff + CORE_A, *B = eff + CORE_B;
        float fA = clampf(mtof(v.pitchCur + mapPitchSemis(A[CF_PITCH]) + mapFineSemis(A[CF_FINE])), 0.5f, sr * 0.45f);
        float a = v.core[0].tick(fA, sr, A[CF_TIMBRE], A[CF_COLOUR], A[CF_SHAPE], 0.f) * A[CF_LEVEL];
        float x = a, b = 0.f;
        if (bOn) {
            float amt = eff[BL_AMT];
            float fB = clampf(mtof(v.pitchCur + mapPitchSemis(B[CF_PITCH]) + mapFineSemis(B[CF_FINE])), 0.5f, sr * 0.45f);
            float pm = bmode == 2 ? a * amt * 2.f : 0.f;
            b = v.core[1].tick(fB, sr, B[CF_TIMBRE], B[CF_COLOUR], B[CF_SHAPE], pm) * B[CF_LEVEL];
            switch (bmode) {
            case 0: x = a * (1.f - amt) + b * amt; break;
            case 1: x = lerpf(a, a * b * 2.f, amt); break;
            case 2: x = b; break;
            default: x = fsin2pi((a + b) * (1.f + amt * 6.f) * 0.25f); break;
            }
        }
        v.coreOut[0] = a; v.coreOut[1] = b;
        if (eff[NOISE] > 0.f) x += v.rng.next() * eff[NOISE] * 0.7f;

        // ---- filter
        float fc = 20.f * fexp2(eff[F_CUT] * 10.f + (eff[F_TRACK] - 0.5f) * 2.f * trackOct);
        float q = 0.5f * fexp2(eff[F_RES] * 6.f);
        if (fc != v.fcCache || q != v.fqCache) { v.fcCache = fc; v.fqCache = q; v.filt.setFast(fc, q, sr); }
        if (eff[F_DRIVE] > 0.001f) x = softclip(x * fexp2(eff[F_DRIVE] * 4.3f));
        float lo, bp, hi;
        v.filt.proc(x, lo, bp, hi);
        float m = eff[F_MODE];
        float y = m < 0.5f ? lerpf(lo, bp, m * 2.f) : lerpf(bp, hi, m * 2.f - 1.f);

        // ---- comb
        if (eff[C_MIX] > 0.001f) {
            float fcomb = mtof(v.pitchCur + mapPitchSemis(eff[C_PITCH]));
            float dl = clampf(sr / fcomb, 2.f, 4090.f);
            float rp = (float)v.cw - dl;
            if (rp < 0.f) rp += 4096.f;
            int ri = (int)rp;
            float fr = rp - ri;
            float rd = v.comb[ri & 4095] + (v.comb[(ri + 1) & 4095] - v.comb[ri & 4095]) * fr;
            float fb = (eff[C_FB] - 0.5f) * 1.96f;
            float yc = clampf(y + fb * rd, -4.f, 4.f);
            v.comb[v.cw] = yc;
            v.cw = (v.cw + 1) & 4095;
            y = lerpf(y, yc * (1.f - std::fabs(fb) * 0.5f), eff[C_MIX]);
        }

        // ---- low pass gate (FG1 is the amp envelope)
        float amp = v.fg[0].out * lerpf(1.f, v.svel, eff[L_VEL]);
        v.vac += (amp - v.vac) * (amp > v.vac ? vacAtk : vacDec);
        float resp = eff[L_RESP];
        float g = lerpf(amp, v.vac, resp);
        if (resp > 0.001f) {
            float w = kTwoPi * 40.f * fexp2(g * 9.f) / sr;
            float c = w / (1.f + w);
            v.lpg1 += (y - v.lpg1) * c;
            v.lpg2 += (v.lpg1 - v.lpg2) * c;
            y = lerpf(y, v.lpg2, resp);
        }
        y *= g;

        // ---- DC block, level, pan
        v.dcY = y - v.dcX + dcR * v.dcY;
        v.dcX = y;
        y = v.dcY * eff[V_LEVEL];
        L[i] += y * v.panL;
        R[i] += y * v.panR;
    }

    v.filt.sanitize();
    if (!std::isfinite(v.dcY) || !std::isfinite(v.lpg2) || !std::isfinite(v.coreOut[0]) || !std::isfinite(v.coreOut[1])) {
        v.active = false; v.gate = false; v.touchId = -1;
        v.coreType[0] = v.coreType[1] = -1;   // forces a clean core reset
        return;
    }
    if (!v.gate && v.fg[0].st == FuncGen::IDLE && v.vac < 1e-4f) { v.active = false; v.touchId = -1; }
}

void Engine::process(float *out, int frames) {
    auto t0 = std::chrono::steady_clock::now();
    int tail = qTail.load(std::memory_order_relaxed);
    while (tail != qHead.load(std::memory_order_acquire)) {
        handle(queue[tail]);
        tail = (tail + 1) % QN;
        qTail.store(tail, std::memory_order_release);
    }

    float Lb[SUB], Rb[SUB];
    int done = 0;
    while (done < frames) {
        int n = std::min(SUB, frames - done);
        for (int p = 0; p < NUM_PARAMS; p++) {
            float t = target[p].load(std::memory_order_relaxed);
            base[p] = gIsChoice[p] ? t : base[p] + (t - base[p]) * 0.3f;
        }
        nActive = 0; nDests = 0;
        for (int s = 0; s < NUM_SLOTS; s++) {
            Slot sl;
            sl.src = slotSrc[s].load(std::memory_order_relaxed);
            sl.via = slotVia[s].load(std::memory_order_relaxed);
            sl.dst = slotDst[s].load(std::memory_order_relaxed);
            float amt = slotAmt[s].load(std::memory_order_relaxed);
            sl.amt = amt * std::fabs(amt);   // finer control near zero
            if (sl.src <= 0 || sl.src >= NUM_SOURCES || sl.dst < 0 || sl.dst >= VOICE_END || gIsChoice[sl.dst] || sl.amt == 0.f) continue;
            if (sl.via < 0 || sl.via >= NUM_SOURCES) sl.via = 0;
            active[nActive++] = sl;
            bool seen = false;
            for (int d = 0; d < nDests; d++) if (dests[d] == sl.dst) seen = true;
            if (!seen) dests[nDests++] = sl.dst;
        }

        std::fill(Lb, Lb + n, 0.f);
        std::fill(Rb, Rb + n, 0.f);
        for (int vi = 0; vi < MAX_VOICES; vi++)
            if (voices[vi].active) renderVoice(voices[vi], Lb, Rb, n);

        float rmHz = mapRingHz(base[RM_FREQ]), dlS = mapDelayS(base[DL_TIME]);
        float dlTone = 500.f * std::pow(2.f, base[DL_TONE] * 5.3f);
        float master = base[G_MASTER] * base[G_MASTER] * 1.6f;
        for (int i = 0; i < n; i++) {
            float l = Lb[i] * 0.6f, r = Rb[i] * 0.6f;
            ring.tick(l, r, rmHz, base[RM_MIX], sr);
            delay.tick(l, r, dlS, base[DL_FB] * 1.1f, base[DL_WOW], dlTone, base[DL_MIX]);
            reverb.tick(l, r, base[RV_SIZE], base[RV_DAMP], base[RV_MIX]);
            l = softclip(l * master);
            r = softclip(r * master);
            if (!std::isfinite(l) || !std::isfinite(r)) { l = r = 0.f; }
            out[2 * (done + i)] = l;
            out[2 * (done + i) + 1] = r;
            peak = std::max(peak * 0.99995f, std::max(std::fabs(l), std::fabs(r)));
        }
        done += n;
    }

    // ---- CPU guard: shrink the voice cap when the callback gets close to its deadline
    float el = std::chrono::duration<float>(std::chrono::steady_clock::now() - t0).count();
    float load = el / ((float)frames / sr);
    cpuLoad = cpuLoad * 0.9f + load * 0.1f;
    if (cpuLoad > 0.8f && voiceCap > 3) {
        voiceCap--;
        cpuLoad = 0.5f;
        lowLoadBlocks = 0;
        // release the oldest voice above the cap
        int cnt = 0; Voice *old = nullptr;
        for (int i = 0; i < MAX_VOICES; i++) if (voices[i].active) { cnt++; if (!old || voices[i].age < old->age) old = &voices[i]; }
        if (cnt > voiceCap && old) { old->gate = false; old->touchId = -1; for (auto &f : old->fg) f.release(1); }
    } else if (cpuLoad < 0.45f && voiceCap < MAX_VOICES) {
        if (++lowLoadBlocks > (int)(sr * 3.f / std::max(frames, 1))) { voiceCap++; lowLoadBlocks = 0; }
    } else lowLoadBlocks = 0;

    int act = 0;
    for (int i = 0; i < MAX_VOICES; i++) {
        Voice &v = voices[i];
        if (v.active) act++;
        stAmp[i].store(v.active ? v.vac : 0.f, std::memory_order_relaxed);
        stPitch[i].store(v.pitchCur, std::memory_order_relaxed);
    }
    stCpu.store(cpuLoad, std::memory_order_relaxed);
    stPeak.store(peak, std::memory_order_relaxed);
    stVoices.store(act, std::memory_order_relaxed);
    stCap.store(voiceCap, std::memory_order_relaxed);
}

void Engine::status(float *o) {
    o[0] = stCpu.load(); o[1] = (float)stVoices.load(); o[2] = stPeak.load(); o[3] = (float)stCap.load();
    for (int i = 0; i < MAX_VOICES; i++) { o[4 + i] = stAmp[i].load(); o[12 + i] = stPitch[i].load(); }
}
