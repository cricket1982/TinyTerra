#include "../app/src/main/cpp/engine.h"
#include <cstdio>
int main() {
    Engine e(48000); float buf[512]; float st[20];
    e.setParam(G_VOICES, 0); e.setParam(GLIDE, 0.f);
    auto run = [&](int n) { for (int i = 0; i < n; i++) e.process(buf, 256); };
    run(2); e.noteOn(1, 60, 0.8f, .5f, .5f, 0); run(4); e.noteOn(2, 67, 0.8f, .5f, .5f, 0); run(4);
    e.status(st); printf("after 2nd note: voices %d pitch %.1f\n", (int)st[1], st[12]);
    e.noteOff(2); run(4); e.status(st); printf("after releasing 2nd: pitch %.1f (expect 60)\n", st[12]);
    e.noteOff(1); run(400); e.status(st); printf("after releasing all: voices %d (expect 0)\n", (int)st[1]);
    e.setParam(G_VOICES, 7); run(2);
    for (int k = 0; k < 12; k++) { e.noteOn(10 + k, 50 + k, .8f, .5f, .5f, .5f); run(1); }
    e.status(st); printf("12 touches on 8 voices: active %d (expect 8)\n", (int)st[1]);
    e.panic(); run(1); e.status(st); printf("after panic: %d\n", (int)st[1]);
}
