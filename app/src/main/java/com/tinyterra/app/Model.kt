package com.tinyterra.app

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** Parameter ids - must match params.h */
object P {
    const val CORE_A = 0
    const val B_ON = 7
    const val CORE_B = 8
    const val TYPE = 0; const val PITCH = 1; const val FINE = 2; const val TIMBRE = 3; const val COLOUR = 4; const val SHAPE = 5; const val LEVEL = 6
    const val BL_MODE = 15; const val BL_AMT = 16; const val NOISE = 17
    const val F_MODE = 18; const val F_CUT = 19; const val F_RES = 20; const val F_TRACK = 21; const val F_DRIVE = 22
    const val C_PITCH = 23; const val C_FB = 24; const val C_MIX = 25
    const val L_RESP = 26; const val L_VEL = 27
    const val GLIDE = 28; const val SPREAD = 29; const val V_LEVEL = 30
    const val FG_BASE = 31; const val CH_BASE = 67; const val VOICE_END = 73
    const val G_VOICES = 73; const val G_MASTER = 74
    const val RM_FREQ = 75; const val RM_MIX = 76
    const val DL_TIME = 77; const val DL_FB = 78; const val DL_WOW = 79; const val DL_TONE = 80; const val DL_MIX = 81
    const val RV_SIZE = 82; const val RV_DAMP = 83; const val RV_MIX = 84
    const val COUNT = 85
    const val RISE = 0; const val FALL = 1; const val SUS = 2; const val CURVE = 3; const val LOOP = 4; const val TRACK = 5
    const val CH_TYPE = 0; const val CH_RATE = 1; const val CH_CHAR = 2
    fun fg(i: Int, f: Int) = FG_BASE + i * 6 + f
    fun ch(i: Int, f: Int) = CH_BASE + i * 3 + f
    fun a(f: Int) = CORE_A + f
    fun b(f: Int) = CORE_B + f

    // modulation sources - must match params.h
    const val S_OFF = 0; const val S_FG1 = 1; const val S_CH1 = 7; const val S_CH2 = 8
    const val S_X = 9; const val S_Y = 10; const val S_PRESS = 11; const val S_VEL = 12; const val S_SLIDE = 13
    const val S_KEY = 14; const val S_TILTX = 15; const val S_TILTY = 16; const val S_RAND = 17
    const val S_COREA = 18; const val S_COREB = 19; const val S_ONE = 20
    fun sFg(i: Int) = S_FG1 + i

    /** FG time in seconds -> normalized */
    fun t(sec: Float) = (ln(sec / 1e-4f) / ln(2f) / 18.2f).coerceIn(0f, 1f)
    /** semitones -> normalized pitch */
    fun st(semis: Float) = 0.5f + semis / 96f
}

class ParamInfo(val id: Int, val name: String, val group: String, val def: Float, val bipolar: Boolean, val choices: List<String>) {
    val isChoice get() = choices.isNotEmpty()
    val key get() = "$group/$name"
}

object Params {
    val all: List<ParamInfo> by lazy {
        Native.paramInfo().mapIndexed { i, s ->
            val f = s.split('\t')
            ParamInfo(i, f[0], f[1], f[2].toFloat(), f[3] == "1", if (f.size > 4 && f[4].isNotEmpty()) f[4].split('|') else emptyList())
        }
    }
    val sources: List<String> by lazy { Native.sourceNames().toList() }
    /** parameters the matrix can modulate */
    val destinations: List<ParamInfo> by lazy { all.filter { it.id < P.VOICE_END && !it.isChoice } }
    operator fun get(id: Int) = all[id]

    /** what Timbre / Colour / Shape mean for each core type */
    val macroNames = listOf(
        listOf("Index", "Ratio", "Feedback"),      // FM
        listOf("Fold", "Symmetry", "Sub FM"),      // Folder
        listOf("Position", "Bend", "Sync"),        // Wavetable
        listOf("Bright", "Strike/Bow", "Decay"),   // String
        listOf("Vowel", "Shift", "Breath"),        // Formant
        listOf("Coupling", "Ratio", "Self FM"),    // Chaos
        listOf("Bright", "Odd/Even", "Stretch"),   // Additive
        listOf("Density", "Resonance", "Noise")    // Particles
    )
}

class Slot(var src: Int = 0, var via: Int = 0, var dst: Int = -1, var amt: Float = 0f) {
    fun copy() = Slot(src, via, dst, amt)
    val used get() = src != 0 && dst >= 0
}

const val NUM_SLOTS = 16

class Patch(var name: String, val v: FloatArray, val slots: Array<Slot>) {
    fun copy(newName: String = name) = Patch(newName, v.copyOf(), Array(NUM_SLOTS) { slots[it].copy() })

    fun sendAll() {
        for (i in v.indices) Native.setParam(i, v[i])
        for (i in slots.indices) sendSlot(i)
    }
    fun sendSlot(i: Int) { val s = slots[i]; Native.setSlot(i, s.src, s.via, s.dst, s.amt) }

    /** add (or reuse) a matrix slot; returns its index or -1 when full */
    fun route(src: Int, dst: Int, amt: Float, via: Int = 0): Int {
        val i = slots.indexOfFirst { !it.used }
        if (i < 0) return -1
        slots[i] = Slot(src, via, dst, amt)
        return i
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("name", name)
        val vals = JSONObject()
        for (p in Params.all) vals.put(p.key, v[p.id].toDouble())
        o.put("values", vals)
        val sl = JSONArray()
        for (s in slots) sl.put(JSONObject().apply {
            put("src", s.src); put("via", s.via)
            put("dst", if (s.dst >= 0) Params[s.dst].key else ""); put("amt", s.amt.toDouble())
        })
        o.put("slots", sl)
        return o
    }

    companion object {
        fun init(name: String = "Init") = Patch(name, FloatArray(P.COUNT) { Params[it].def }, Array(NUM_SLOTS) { Slot() })

        fun fromJson(o: JSONObject): Patch {
            val p = init(o.optString("name", "Patch"))
            val vals = o.optJSONObject("values")
            if (vals != null) for (info in Params.all) if (vals.has(info.key)) p.v[info.id] = vals.getDouble(info.key).toFloat()
            val sl = o.optJSONArray("slots")
            if (sl != null) for (i in 0 until minOf(NUM_SLOTS, sl.length())) {
                val s = sl.getJSONObject(i)
                val key = s.optString("dst")
                p.slots[i] = Slot(s.optInt("src"), s.optInt("via"), Params.all.firstOrNull { it.key == key }?.id ?: -1, s.optDouble("amt").toFloat())
            }
            return p
        }
    }
}

/** Settings for the performance grid (kept separately from patches). */
class PlaySettings {
    var root = 0               // 0 = C
    var octave = 3             // bottom-left cell sits in this octave (C3 = MIDI 48)
    var scale = 1              // index into Scales.all (custom Scala scale = -1)
    var custom: Scale? = null
    var cols = 6
    var rows = 4
    var rowStep = 3            // scale steps between rows
    var slide = 0              // 0 lock to cell, 1 glide pitch, 2 retrigger
    var tilt = false
    var touchVel = true
    var pressSens = 0.5f
    var quick = intArrayOf(P.a(P.TIMBRE), P.a(P.COLOUR), P.BL_AMT, P.F_CUT, P.F_RES, P.DL_MIX, P.RV_MIX)

    val currentScale: Scale get() = if (scale < 0) (custom ?: Scales.all[0]) else Scales.all[scale.coerceIn(0, Scales.all.size - 1)]

    fun toJson() = JSONObject().apply {
        put("root", root); put("octave", octave); put("scale", scale); put("cols", cols); put("rows", rows)
        put("rowStep", rowStep); put("slide", slide); put("tilt", tilt); put("touchVel", touchVel); put("pressSens", pressSens.toDouble())
        custom?.let { put("custom", it.toJson()) }
        put("quick", JSONArray().apply { quick.forEach { put(it) } })
    }

    companion object {
        fun fromJson(o: JSONObject) = PlaySettings().apply {
            root = o.optInt("root", 0); octave = o.optInt("octave", 3); scale = o.optInt("scale", 1)
            cols = o.optInt("cols", 6); rows = o.optInt("rows", 4); rowStep = o.optInt("rowStep", 3)
            slide = o.optInt("slide", 0); tilt = o.optBoolean("tilt", false); touchVel = o.optBoolean("touchVel", true)
            pressSens = o.optDouble("pressSens", 0.5).toFloat()
            custom = o.optJSONObject("custom")?.let { Scale.fromJson(it) }
            if (scale < 0 && custom == null) scale = 1
            o.optJSONArray("quick")?.let { a -> if (a.length() == quick.size) quick = IntArray(a.length()) { a.getInt(it) } }
        }
    }
}

/** Factory patches. Each one starts from Init and changes a few things. */
object Factory {
    private fun make(name: String, f: Patch.() -> Unit) = Patch.init(name).apply(f)
    private fun Patch.set(id: Int, value: Float) { v[id] = value }

    val all: List<Patch> by lazy {
        listOf(
            make("Init") {
                route(P.S_Y, P.a(P.TIMBRE), 0.6f)
                route(P.S_PRESS, P.F_CUT, 0.5f)
            },
            make("Soft Clay") {
                set(P.a(P.TYPE), 1f); set(P.a(P.TIMBRE), 0.15f); set(P.a(P.SHAPE), 0.2f)
                set(P.L_RESP, 0.9f); set(P.F_CUT, 0.62f)
                set(P.fg(0, P.RISE), P.t(0.008f)); set(P.fg(0, P.FALL), P.t(1.2f)); set(P.fg(0, P.SUS), 0.55f)
                set(P.RV_MIX, 0.35f)
                route(P.S_Y, P.a(P.TIMBRE), 0.75f)
                route(P.S_X, P.a(P.COLOUR), 0.5f)
                route(P.S_PRESS, P.F_CUT, 0.55f)
                route(P.S_CH1, P.a(P.SHAPE), 0.3f)
            },
            make("Glass Bells") {
                set(P.a(P.TYPE), 0f); set(P.a(P.COLOUR), 7f / 15f); set(P.a(P.TIMBRE), 0.35f)
                set(P.fg(0, P.RISE), P.t(0.002f)); set(P.fg(0, P.FALL), P.t(3.5f)); set(P.fg(0, P.SUS), 0f); set(P.fg(0, P.CURVE), 0.85f)
                set(P.fg(1, P.RISE), P.t(0.001f)); set(P.fg(1, P.FALL), P.t(0.8f)); set(P.fg(1, P.SUS), 0f)
                set(P.L_RESP, 0.3f); set(P.F_CUT, 0.95f); set(P.RV_SIZE, 0.85f); set(P.RV_MIX, 0.4f)
                route(P.sFg(1), P.a(P.TIMBRE), 0.6f, P.S_VEL)
                route(P.S_Y, P.a(P.TIMBRE), 0.5f)
                route(P.S_TILTX, P.a(P.COLOUR), 0.15f)
                route(P.S_SLIDE, P.a(P.FINE), 0.3f)
            },
            make("Bowed Wood") {
                set(P.a(P.TYPE), 3f); set(P.a(P.TIMBRE), 0.45f); set(P.a(P.COLOUR), 0.55f); set(P.a(P.SHAPE), 0.75f)
                set(P.fg(0, P.RISE), P.t(0.08f)); set(P.fg(0, P.FALL), P.t(1.5f)); set(P.fg(0, P.SUS), 0.9f)
                set(P.F_CUT, 0.8f); set(P.L_RESP, 0.4f); set(P.RV_MIX, 0.3f)
                route(P.S_PRESS, P.a(P.COLOUR), 0.75f)
                route(P.S_Y, P.a(P.TIMBRE), 0.6f)
                route(P.S_SLIDE, P.a(P.FINE), 0.25f)
            },
            make("Vowel Choir") {
                set(P.a(P.TYPE), 4f); set(P.a(P.TIMBRE), 0.2f); set(P.a(P.SHAPE), 0.1f)
                set(P.B_ON, 1f); set(P.b(P.TYPE), 4f); set(P.b(P.FINE), 0.56f); set(P.b(P.TIMBRE), 0.25f); set(P.BL_AMT, 0.5f)
                set(P.fg(0, P.RISE), P.t(0.25f)); set(P.fg(0, P.FALL), P.t(2f)); set(P.fg(0, P.SUS), 0.85f)
                set(P.GLIDE, 0.25f); set(P.SPREAD, 0.8f); set(P.RV_SIZE, 0.8f); set(P.RV_MIX, 0.45f)
                route(P.S_Y, P.a(P.TIMBRE), 0.9f)
                route(P.S_Y, P.b(P.TIMBRE), 0.9f)
                route(P.S_CH1, P.b(P.TIMBRE), 0.25f)
                route(P.S_PRESS, P.a(P.SHAPE), 0.5f)
            },
            make("Audio Rate Bloom") {
                // FG3 loops at the note's own frequency (key tracked) and folds the sine
                set(P.a(P.TYPE), 1f); set(P.a(P.TIMBRE), 0.05f)
                set(P.fg(2, P.RISE), P.t(0.0019f)); set(P.fg(2, P.FALL), P.t(0.0019f)); set(P.fg(2, P.TRACK), 1f); set(P.fg(2, P.LOOP), 2f)
                set(P.fg(0, P.RISE), P.t(0.01f)); set(P.fg(0, P.FALL), P.t(1.5f)); set(P.fg(0, P.SUS), 0.7f)
                set(P.fg(3, P.RISE), P.t(4f)); set(P.fg(3, P.FALL), P.t(4f)); set(P.fg(3, P.LOOP), 2f)
                set(P.F_CUT, 0.85f); set(P.L_RESP, 0.6f); set(P.DL_MIX, 0.25f)
                route(P.sFg(2), P.a(P.TIMBRE), 0.8f, P.S_Y)
                route(P.S_X, P.fg(2, P.RISE), 0.35f)
                route(P.S_PRESS, P.a(P.COLOUR), 0.45f)
                route(P.sFg(3), P.a(P.SHAPE), 0.4f)
            },
            make("Chaos Garden") {
                set(P.a(P.TYPE), 5f); set(P.a(P.TIMBRE), 0.25f); set(P.a(P.COLOUR), 0.2f)
                set(P.C_MIX, 0.4f); set(P.C_PITCH, P.st(12f)); set(P.C_FB, 0.85f)
                set(P.ch(1, P.CH_RATE), 0.35f); set(P.fg(0, P.FALL), P.t(2f))
                set(P.DL_MIX, 0.3f); set(P.DL_FB, 0.55f); set(P.RV_MIX, 0.3f)
                route(P.S_Y, P.a(P.TIMBRE), 0.8f)
                route(P.S_CH2, P.a(P.PITCH), 0.06f)
                route(P.S_X, P.a(P.COLOUR), 0.6f)
                route(P.S_PRESS, P.a(P.SHAPE), 0.7f)
            },
            make("Particle Rain") {
                set(P.a(P.TYPE), 7f); set(P.a(P.TIMBRE), 0.35f); set(P.a(P.COLOUR), 0.7f)
                set(P.fg(0, P.RISE), P.t(0.3f)); set(P.fg(0, P.FALL), P.t(3f)); set(P.fg(0, P.SUS), 0.9f)
                set(P.SPREAD, 1f); set(P.RV_SIZE, 0.9f); set(P.RV_MIX, 0.5f); set(P.DL_MIX, 0.25f)
                route(P.S_X, P.a(P.TIMBRE), 0.7f)
                route(P.S_Y, P.a(P.COLOUR), 0.55f)
                route(P.S_PRESS, P.a(P.SHAPE), 0.6f)
            },
            make("Cross Mod") {
                set(P.a(P.TYPE), 0f); set(P.a(P.COLOUR), 0.13f); set(P.a(P.TIMBRE), 0.2f)
                set(P.B_ON, 1f); set(P.b(P.TYPE), 1f); set(P.b(P.TIMBRE), 0.2f); set(P.BL_MODE, 2f); set(P.BL_AMT, 0.1f)
                set(P.F_CUT, 0.8f); set(P.L_RESP, 0.5f)
                route(P.S_Y, P.BL_AMT, 0.8f)
                route(P.S_PRESS, P.b(P.TIMBRE), 0.6f)
                route(P.S_X, P.a(P.PITCH), 0.25f)
            },
            make("Ring Drone") {
                set(P.a(P.TYPE), 6f); set(P.a(P.TIMBRE), 0.6f)
                set(P.B_ON, 1f); set(P.b(P.TYPE), 2f); set(P.b(P.PITCH), P.st(7f)); set(P.BL_MODE, 1f); set(P.BL_AMT, 0.4f)
                set(P.fg(0, P.RISE), P.t(1.5f)); set(P.fg(0, P.FALL), P.t(4f)); set(P.fg(0, P.SUS), 1f)
                set(P.ch(0, P.CH_RATE), 0.25f); set(P.RV_SIZE, 0.95f); set(P.RV_MIX, 0.5f)
                route(P.S_CH1, P.BL_AMT, 0.4f)
                route(P.S_Y, P.b(P.TIMBRE), 0.8f)
                route(P.S_X, P.a(P.SHAPE), 0.5f)
                route(P.S_PRESS, P.F_CUT, 0.4f)
            },
            make("Mono Bass") {
                set(P.G_VOICES, 0f); set(P.GLIDE, 0.2f)
                set(P.a(P.TYPE), 2f); set(P.a(P.TIMBRE), 2f / 7f); set(P.a(P.PITCH), P.st(-12f))
                set(P.F_CUT, 0.35f); set(P.F_RES, 0.45f); set(P.F_DRIVE, 0.3f); set(P.L_RESP, 0f)
                set(P.fg(1, P.RISE), P.t(0.002f)); set(P.fg(1, P.FALL), P.t(0.35f)); set(P.fg(1, P.SUS), 0.1f)
                set(P.RV_MIX, 0.05f); set(P.DL_MIX, 0f)
                route(P.sFg(1), P.F_CUT, 0.55f)
                route(P.S_Y, P.F_CUT, 0.5f)
                route(P.S_PRESS, P.F_RES, 0.5f)
            },
            make("Tilt Shimmer") {
                set(P.a(P.TYPE), 2f); set(P.a(P.TIMBRE), 0.5f)
                set(P.B_ON, 1f); set(P.b(P.TYPE), 2f); set(P.b(P.PITCH), P.st(12f)); set(P.b(P.FINE), 0.53f); set(P.BL_AMT, 0.35f)
                set(P.fg(0, P.RISE), P.t(0.05f)); set(P.fg(0, P.FALL), P.t(2.5f))
                set(P.DL_MIX, 0.35f); set(P.DL_FB, 0.6f); set(P.RV_MIX, 0.45f); set(P.RV_SIZE, 0.8f)
                route(P.S_TILTX, P.a(P.TIMBRE), 0.7f)
                route(P.S_TILTY, P.a(P.COLOUR), 0.6f)
                route(P.S_Y, P.b(P.TIMBRE), 0.8f)
                route(P.S_PRESS, P.F_CUT, 0.4f)
            }
        )
    }
}
