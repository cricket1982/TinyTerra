# TinyTerra

A touch synth for Android tablets, in the spirit of the SOMA Terra: a grid of large pads that each send
X, Y, pressure and slide per finger (MPE style) into a deep two-core synth voice.

- **PLAY** – note grid (scales incl. microtonal and Scala .scl import), hold, tilt, glide/retrigger slides, 7 quick knobs
- **SYNTH** – Core A + Core B (FM, Folder, Wavetable, String, Formant, Chaos, Additive, Particles), Blend (Mix / Ring / FM A>B / Fold), filter, comb, low-pass gate
- **MOD** – 6 function generators (envelopes or loops, 0.1 ms – 30 s, key-tracked, so they reach audio rate), 2 chaos sources, 16-slot matrix with via
- **FX** – ring mod, tape delay, reverb, touch settings

Builds on GitHub Actions: push a tag like `v0.1` and the APK is attached to a release.
`test/` holds a desktop check of the engine (`g++ -std=c++17 -O3 test/render.cpp app/src/main/cpp/engine.cpp`).
