package com.tinyterra.app

/** JNI bridge to the C++ engine (libtinyterra.so). */
object Native {
    init { System.loadLibrary("tinyterra") }

    @JvmStatic external fun start()
    @JvmStatic external fun stop()
    @JvmStatic external fun sampleRate(): Int
    /** builds the wavetables (slow-ish, call on a background thread) */
    @JvmStatic external fun warmup()

    /** one entry per parameter: "name\tgroup\tdefault\tbipolar(0/1)\tchoice|choice|…" */
    @JvmStatic external fun paramInfo(): Array<String>
    @JvmStatic external fun paramText(id: Int, v: Float): String
    @JvmStatic external fun sourceNames(): Array<String>
    @JvmStatic external fun voiceParamCount(): Int

    @JvmStatic external fun setParam(id: Int, v: Float)
    @JvmStatic external fun setSlot(i: Int, src: Int, via: Int, dst: Int, amt: Float)

    @JvmStatic external fun noteOn(id: Int, pitch: Float, vel: Float, x: Float, y: Float, z: Float)
    @JvmStatic external fun touch(id: Int, pitch: Float, vel: Float, x: Float, y: Float, z: Float, slide: Float)
    @JvmStatic external fun noteOff(id: Int)
    @JvmStatic external fun panic()
    @JvmStatic external fun setTilt(x: Float, y: Float)

    /** [0] cpu 0..1 [1] active voices [2] peak [3] voice cap [4..11] amp per voice [12..19] pitch per voice */
    @JvmStatic external fun status(out: FloatArray)
}
