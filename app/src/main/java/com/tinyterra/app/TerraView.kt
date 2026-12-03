package com.tinyterra.app

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

object Col {
    const val bg = 0xFF16120E.toInt()
    const val panel = 0xFF211B15.toInt()
    const val panel2 = 0xFF2E261E.toInt()
    const val panel3 = 0xFF3A3026.toInt()
    const val well = 0xFF0E0B08.toInt()
    const val text = 0xFFEDE4D8.toInt()
    const val sub = 0xFFA89A88.toInt()
    const val dim = 0xFF5E5145.toInt()
    const val amber = 0xFFE8A24A.toInt()
    const val moss = 0xFF8FC27A.toInt()
    const val sky = 0xFF6FA8C9.toInt()
    const val clay = 0xFFE0704E.toInt()
    const val violet = 0xFFB08FD8.toInt()
    const val root = 0xFF3A2E20.toInt()
}

/** A hit region registered while drawing (immediate-mode UI: controls are rebuilt every frame). */
class Ctl(val r: RectF) {
    var tap: (() -> Unit)? = null
    var long: (() -> Unit)? = null
    var dbl: (() -> Unit)? = null
    var get: (() -> Float)? = null
    var set: ((Float) -> Unit)? = null
    var sens = 1f            // pixels for the full 0..1 range
    var horizontal = false
    var lo = 0f
    var hi = 1f
}

private class Drag(val ctl: Ctl, val x0: Float, val y0: Float, val v0: Float) {
    var moved = false
    var longDone = false
    var longTask: Runnable? = null
}

private class GridTouch(var id: Int, var row: Int, var col: Int, val t0: Long, val x0: Float) {
    var pitch = 60f
    var vel = 0.8f
    var peakZ = 0f
    var x = 0.5f
    var y = 0.5f
    var z = 0f
    var px = 0f
    var py = 0f
    var slide = 0f
}

@SuppressLint("ViewConstructor")
class TerraView(private val app: MainActivity) : View(app) {

    private var page = 0                       // 0 play, 1 synth, 2 mod, 3 fx
    private var u = 1f                         // design unit -> pixels (layout is designed for 1280 x 800)
    private val ctls = ArrayList<Ctl>()
    private val drags = HashMap<Int, Drag>()
    private val grid = HashMap<Int, GridTouch>()
    private val held = ArrayList<GridTouch>()  // notes kept by Hold
    private var hold = false
    private var nextId = 1
    private val gridR = RectF()
    private var zMin = -1f
    private val handler = Handler(Looper.getMainLooper())
    private var lastTapCtl: RectF? = null
    private var lastTapTime = 0L

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tmp = RectF()

    private val names = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

    private val patch get() = app.patch
    private val play get() = app.play

    // ================================================================== drawing helpers
    private fun rect(l: Float, t: Float, w: Float, h: Float) = RectF(l * u, t * u, (l + w) * u, (t + h) * u)

    private fun box(r: RectF, color: Int, rad: Float = 8f) {
        fill.color = color
        canvas.drawRoundRect(r, rad * u, rad * u, fill)
    }

    private fun text(s: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT, bold: Boolean = false) {
        txt.textSize = size * u
        txt.color = color
        txt.textAlign = align
        txt.isFakeBoldText = bold
        canvas.drawText(s, x, y, txt)
    }

    private fun ctl(r: RectF): Ctl = Ctl(r).also { ctls.add(it) }

    private fun button(r: RectF, label: String, on: Boolean = false, accent: Int = Col.amber, size: Float = 15f, tap: (() -> Unit)? = null): Ctl {
        box(r, if (on) accent else Col.panel2, 7f)
        text(label, r.centerX(), r.centerY() + size * 0.35f * u, size, if (on) Col.bg else Col.text, Paint.Align.CENTER, on)
        return ctl(r).also { it.tap = tap }
    }

    private fun panel(l: Float, t: Float, w: Float, h: Float, title: String, accent: Int = Col.amber): RectF {
        val r = rect(l, t, w, h)
        box(r, Col.panel, 10f)
        fill.color = accent
        canvas.drawRoundRect(RectF(r.left, r.top, r.left + 5 * u, r.top + 26 * u), 2 * u, 2 * u, fill)
        text(title, r.left + 14 * u, r.top + 19 * u, 15f, Col.text, bold = true)
        return r
    }

    private fun setP(id: Int, v: Float) { patch.v[id] = v; Native.setParam(id, v) }

    private fun modDepth(id: Int): Float {
        var d = 0f
        for (s in patch.slots) if (s.used && s.dst == id) d += s.amt * abs(s.amt)
        return d
    }

    /** a knob at design coordinates (cx, cy) */
    private fun knobRaw(cx: Float, cy: Float, label: String, value: String, v: Float, bipolar: Boolean, depth: Float,
                        accent: Int = Col.amber, rad: Float = 22f): Ctl {
        val x = cx * u; val y = cy * u; val r = rad * u
        tmp.set(x - r, y - r, x + r, y + r)
        stroke.strokeWidth = 5 * u
        stroke.color = Col.well
        canvas.drawArc(tmp, 135f, 270f, false, stroke)
        stroke.color = accent
        if (bipolar) {
            val a = (v - 0.5f) * 270f
            canvas.drawArc(tmp, 270f + min(a, 0f), abs(a), false, stroke)
        } else canvas.drawArc(tmp, 135f, 270f * v, false, stroke)
        if (depth != 0f) {
            val e = (v + depth).coerceIn(0f, 1f)
            tmp.inset(-7 * u, -7 * u)
            stroke.strokeWidth = 3 * u
            stroke.color = Col.violet
            val a0 = 135f + 270f * min(v, e)
            canvas.drawArc(tmp, a0, 270f * abs(e - v) + 0.5f, false, stroke)
        }
        val ang = Math.toRadians((135.0 + 270.0 * v))
        stroke.strokeWidth = 3 * u
        stroke.color = Col.text
        canvas.drawLine(x + cos(ang).toFloat() * r * 0.35f, y + sin(ang).toFloat() * r * 0.35f, x + cos(ang).toFloat() * r * 0.9f, y + sin(ang).toFloat() * r * 0.9f, stroke)
        text(label, x, y + r + 17 * u, 12.5f, Col.sub, Paint.Align.CENTER)
        text(value, x, y + r + 32 * u, 12.5f, Col.text, Paint.Align.CENTER)
        return ctl(RectF(x - r - 14 * u, y - r - 8 * u, x + r + 14 * u, y + r + 36 * u)).also { it.sens = 230 * u }
    }

    private val pitchIds = setOf(P.a(P.PITCH), P.b(P.PITCH), P.C_PITCH)

    private fun knob(cx: Float, cy: Float, id: Int, label: String? = null, accent: Int = Col.amber, rad: Float = 22f): Ctl {
        val info = Params[id]
        val v = patch.v[id]
        val c = knobRaw(cx, cy, label ?: info.name, Native.paramText(id, v), v, info.bipolar, if (id < P.VOICE_END) modDepth(id) else 0f, accent, rad)
        c.get = { patch.v[id] }
        c.set = { nv -> setP(id, if (id in pitchIds) (nv * 96f).roundToInt() / 96f else nv) }
        c.dbl = { setP(id, info.def) }
        if (id < P.VOICE_END) c.long = { modulateMenu(id) }
        return c
    }

    private fun choice(r: RectF, id: Int, label: String? = null, accent: Int = Col.amber): Ctl {
        val info = Params[id]
        val idx = patch.v[id].toInt().coerceIn(0, info.choices.size - 1)
        box(r, Col.panel2, 7f)
        text(label ?: info.name, r.left + 10 * u, r.centerY() + 5 * u, 13f, Col.sub)
        text(info.choices[idx], r.right - 10 * u, r.centerY() + 5.5f * u, 15f, accent, Paint.Align.RIGHT, true)
        return ctl(r).also {
            it.tap = {
                if (info.choices.size <= 3) setP(id, ((idx + 1) % info.choices.size).toFloat())
                else app.pick(label ?: info.name, info.choices) { i -> setP(id, i.toFloat()) }
            }
        }
    }

    fun destName(id: Int): String {
        val info = Params[id]
        val f = when (id) { in P.CORE_A..P.CORE_A + 6 -> id - P.CORE_A; in P.CORE_B..P.CORE_B + 6 -> id - P.CORE_B; else -> -1 }
        if (f in P.TIMBRE..P.SHAPE) {
            val type = patch.v[if (id < P.CORE_B) P.a(P.TYPE) else P.b(P.TYPE)].toInt().coerceIn(0, 7)
            return "${info.group} ${Params.macroNames[type][f - P.TIMBRE]}"
        }
        return "${info.group} ${info.name}"
    }

    private fun modulateMenu(id: Int) {
        val existing = patch.slots.withIndex().filter { it.value.used && it.value.dst == id }
        val items = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        for ((i, s) in existing) {
            items.add("Remove ${Params.sources[s.src]} (${(s.amt * 100).roundToInt()}%)")
            acts.add { patch.slots[i] = Slot(); patch.sendSlot(i) }
        }
        for (s in 1 until Params.sources.size) {
            items.add("+ ${Params.sources[s]}")
            acts.add {
                val i = patch.route(s, id, 0.3f)
                if (i < 0) app.toast("All 16 matrix slots are in use")
                else { patch.sendSlot(i); app.toast("${Params.sources[s]} → ${destName(id)} added. Adjust depth on MOD") }
            }
        }
        app.pick("Modulate ${destName(id)}", items) { acts[it]() }
    }

    // ================================================================== frame
    private lateinit var canvas: Canvas

    override fun onDraw(c: Canvas) {
        canvas = c
        u = min(width / 1280f, height / 800f)
        ctls.clear()
        c.drawColor(Col.bg)
        drawTop()
        when (page) {
            0 -> drawPlay()
            1 -> drawSynth()
            2 -> drawMod()
            else -> drawFx()
        }
    }

    private fun drawTop() {
        val tabs = listOf("PLAY", "SYNTH", "MOD", "FX")
        for (i in tabs.indices) button(rect(10f + i * 104f, 8f, 98f, 42f), tabs[i], page == i, size = 16f) { page = i; if (i != 0) releaseGrid() }
        button(rect(440f, 8f, 300f, 42f), patch.name, size = 16f) { app.presetMenu() }
        val cpu = (app.status[0] * 100).roundToInt()
        val vox = app.status[1].toInt()
        val cap = app.status[3].toInt()
        text("CPU $cpu%", 760 * u, 26 * u, 13f, if (cpu > 70) Col.clay else Col.sub)
        text("voices $vox/${min(cap, patch.v[P.G_VOICES].toInt() + 1)}", 760 * u, 44 * u, 13f, Col.sub)
        // output meter
        val pk = app.status[2].coerceIn(0f, 1f)
        box(rect(880f, 20f, 160f, 16f), Col.well, 4f)
        box(RectF(880 * u, 20 * u, (880 + 160 * pk) * u, 36 * u), if (pk > 0.95f) Col.clay else Col.moss, 4f)
        button(rect(1060f, 8f, 100f, 42f), if (hold) "HOLD ●" else "HOLD", hold, Col.moss) { setHold(!hold) }
        button(rect(1170f, 8f, 100f, 42f), "PANIC", accent = Col.clay) { releaseAll(); Native.panic() }
    }

    // ================================================================== PLAY
    private fun pitchAt(row: Int, col: Float): Float {
        val sc = play.currentScale
        val base = 12f * (play.octave + 1) + play.root
        val c0 = floor(col).toInt()
        val fr = col - c0
        val p0 = sc.semis(c0 + row * play.rowStep)
        if (fr < 1e-4f) return base + p0
        val p1 = sc.semis(c0 + 1 + row * play.rowStep)
        return base + p0 + (p1 - p0) * fr
    }

    private fun noteLabel(row: Int, col: Int): String {
        val sc = play.currentScale
        val deg = col + row * play.rowStep
        val semis = sc.semis(deg)
        return if (sc.is12) {
            val m = (12 * (play.octave + 1) + play.root + semis).roundToInt()
            names[Math.floorMod(m, 12)] + (Math.floorDiv(m, 12) - 1)
        } else {
            val d = Math.floorMod(deg, sc.size)
            "${d + 1}·${(semis * 100f).roundToInt() % sc.period.roundToInt()}¢"
        }
    }

    private fun drawPlay() {
        val y = 60f
        val sc = play.currentScale
        button(rect(10f, y, 190f, 40f), "Scale: ${sc.name}", size = 14f) {
            val items = Scales.all.map { it.name } + listOf("Load Scala file…") + (play.custom?.let { listOf("Custom: ${it.name}") } ?: emptyList())
            app.pick("Scale", items) { i ->
                when {
                    i < Scales.all.size -> play.scale = i
                    i == Scales.all.size -> app.openScala()
                    else -> play.scale = -1
                }
            }
        }
        button(rect(206f, y, 90f, 40f), "Root ${names[play.root]}", size = 14f) { app.pick("Root", names.toList()) { play.root = it } }
        button(rect(302f, y, 40f, 40f), "−") { play.octave = (play.octave - 1).coerceAtLeast(0) }
        text("Oct ${play.octave}", 366 * u, (y + 26) * u, 14f, Col.text, Paint.Align.CENTER)
        button(rect(390f, y, 40f, 40f), "+") { play.octave = (play.octave + 1).coerceAtMost(7) }
        button(rect(436f, y, 110f, 40f), "Grid ${play.cols}×${play.rows}", size = 14f) {
            val opts = listOf(4 to 3, 5 to 3, 6 to 4, 8 to 4, 8 to 5, 10 to 6, 12 to 6)
            app.pick("Grid (columns × rows)", opts.map { "${it.first} × ${it.second}" }) { i -> releaseGrid(); play.cols = opts[i].first; play.rows = opts[i].second }
        }
        button(rect(552f, y, 40f, 40f), "−") { play.rowStep = (play.rowStep - 1).coerceAtLeast(0) }
        text("Row +${play.rowStep}", 626 * u, (y + 26) * u, 14f, Col.text, Paint.Align.CENTER)
        button(rect(660f, y, 40f, 40f), "+") { play.rowStep = (play.rowStep + 1).coerceAtMost(24) }
        val slides = listOf("Slide: lock", "Slide: glide", "Slide: retrig")
        button(rect(706f, y, 130f, 40f), slides[play.slide], size = 14f) { releaseGrid(); play.slide = (play.slide + 1) % 3 }
        button(rect(842f, y, 100f, 40f), if (play.tilt) "Tilt on" else "Tilt off", play.tilt, Col.sky, 14f) { app.setTilt(!play.tilt) }
        val mono = patch.v[P.G_VOICES] < 0.5f
        button(rect(948f, y, 100f, 40f), if (mono) "Mono" else "Poly", mono, Col.violet, 14f) {
            setP(P.G_VOICES, if (mono) 7f else 0f)
        }
        if (play.tilt) {
            val t = app.tiltNow
            box(rect(1054f, y, 40f, 40f), Col.well, 6f)
            fill.color = Col.sky
            canvas.drawCircle((1074 + t[0] * 16) * u, (y + 20 - t[1] * 16) * u, 5 * u, fill)
        }

        // quick knobs (assign on the FX page)
        for ((i, id) in play.quick.withIndex()) knob(1220f, 140f + i * 92f, id, shortName(id), Col.amber, 21f)

        // grid
        gridR.set(10 * u, (y + 50) * u, 1160 * u, 790 * u)
        val cols = play.cols; val rows = play.rows
        val gap = 6 * u
        val cw = (gridR.width() - gap * (cols - 1)) / cols
        val ch = (gridR.height() - gap * (rows - 1)) / rows
        val lit = HashSet<Int>()
        for (t in grid.values) lit.add(t.row * 100 + t.col)
        for (t in held) lit.add(t.row * 100 + t.col)
        for (r in 0 until rows) for (c in 0 until cols) {
            val left = gridR.left + c * (cw + gap)
            val top = gridR.bottom - (r + 1) * ch - r * gap
            val cell = RectF(left, top, left + cw, top + ch)
            val deg = c + r * play.rowStep
            val isRoot = Math.floorMod(deg, sc.size) == 0
            box(cell, if (r * 100 + c in lit) Col.panel3 else if (isRoot) Col.root else Col.panel, 12f)
            if (r * 100 + c in lit) {
                stroke.color = Col.amber; stroke.strokeWidth = 2 * u
                canvas.drawRoundRect(cell, 12 * u, 12 * u, stroke)
            }
            text(noteLabel(r, c), cell.left + 10 * u, cell.top + 22 * u, 14f, if (isRoot) Col.amber else Col.sub)
        }
        // fingers
        for (t in grid.values + held) {
            fill.color = (if (held.contains(t)) Col.moss else Col.amber) and 0x00FFFFFF or (0x90 shl 24)
            canvas.drawCircle(t.px, t.py, (16 + t.z * 46) * u, fill)
            stroke.color = Col.text; stroke.strokeWidth = 1.5f * u
            canvas.drawCircle(t.px, t.py, (16 + t.vel * 46) * u, stroke)
        }
    }

    private fun shortName(id: Int): String {
        val n = destNameOrGlobal(id)
        return if (n.length > 14) n.take(13) + "…" else n
    }
    private fun destNameOrGlobal(id: Int) = if (id < P.VOICE_END) destName(id) else "${Params[id].group} ${Params[id].name}"

    private fun cellAt(x: Float, y: Float): Pair<Int, Int> {
        val gap = 6 * u
        val cw = (gridR.width() - gap * (play.cols - 1)) / play.cols
        val ch = (gridR.height() - gap * (play.rows - 1)) / play.rows
        val c = ((x - gridR.left) / (cw + gap)).toInt().coerceIn(0, play.cols - 1)
        val r = ((gridR.bottom - y) / (ch + gap)).toInt().coerceIn(0, play.rows - 1)
        return Pair(r, c)
    }

    private fun cellRect(r: Int, c: Int): RectF {
        val gap = 6 * u
        val cw = (gridR.width() - gap * (play.cols - 1)) / play.cols
        val ch = (gridR.height() - gap * (play.rows - 1)) / play.rows
        val left = gridR.left + c * (cw + gap)
        val top = gridR.bottom - (r + 1) * ch - r * gap
        return RectF(left, top, left + cw, top + ch)
    }

    /** contact size -> 0..1 pressure, self-calibrating to the lightest touch seen */
    private fun pressure(e: MotionEvent, i: Int): Float {
        var raw = e.getTouchMajor(i)
        if (raw <= 0f) raw = e.getSize(i) * 1000f
        if (raw <= 0f) return 0.5f
        if (zMin < 0f || raw < zMin) zMin = raw
        val range = 3.2f - 2f * play.pressSens          // how much bigger than the lightest touch counts as full pressure
        return ((raw / zMin - 1f) / (range - 1f)).coerceIn(0f, 1f)
    }

    private fun updateTouch(t: GridTouch, x: Float, y: Float, z: Float, now: Long) {
        t.px = x; t.py = y; t.z = z
        val cell = cellRect(t.row, t.col)
        if (play.slide == 1) {
            // glide: pitch follows the finger across the row; X/Y are measured in the cell under the finger
            val gap = 6 * u
            val cw = (gridR.width() - gap * (play.cols - 1)) / play.cols
            val colF = (x - gridR.left) / (cw + gap) - 0.5f + gap / (2 * (cw + gap))
            t.pitch = pitchAt(t.row, colF.coerceIn(-0.5f, play.cols - 0.5f))
            val (_, c) = cellAt(x, y)
            val cr = cellRect(t.row, c)
            t.x = ((x - cr.left) / cr.width()).coerceIn(0f, 1f)
        } else t.x = ((x - cell.left) / cell.width()).coerceIn(0f, 1f)
        t.y = ((cell.bottom - y) / cell.height()).coerceIn(0f, 1f)
        t.slide = ((x - t.x0) / cell.width()).coerceIn(-1f, 1f)
        if (now - t.t0 < 60) {
            t.peakZ = maxOf(t.peakZ, z)
            if (play.touchVel) t.vel = 0.3f + 0.7f * t.peakZ
        }
    }

    private fun gridDown(pid: Int, x: Float, y: Float, z: Float) {
        val (r, c) = cellAt(x, y)
        // with Hold on, touching a held cell takes that note back
        held.firstOrNull { it.row == r && it.col == c }?.let { Native.noteOff(it.id); held.remove(it) }
        val now = SystemClock.uptimeMillis()
        val t = GridTouch(nextId++, r, c, now, x)
        t.pitch = pitchAt(r, c.toFloat())
        t.vel = if (play.touchVel) 0.3f + 0.7f * z else 0.8f
        t.peakZ = z
        updateTouch(t, x, y, z, now)
        grid[pid] = t
        Native.noteOn(t.id, t.pitch, t.vel, t.x, t.y, t.z)
    }

    private fun gridMove(pid: Int, x: Float, y: Float, z: Float) {
        val t = grid[pid] ?: return
        val now = SystemClock.uptimeMillis()
        if (play.slide == 2) {
            val (r, c) = cellAt(x, y)
            if (r != t.row || c != t.col) {
                Native.noteOff(t.id)
                val nt = GridTouch(nextId++, r, c, now, x)
                nt.pitch = pitchAt(r, c.toFloat()); nt.vel = t.vel; nt.peakZ = z
                updateTouch(nt, x, y, z, now)
                grid[pid] = nt
                Native.noteOn(nt.id, nt.pitch, nt.vel, nt.x, nt.y, nt.z)
                return
            }
        }
        updateTouch(t, x, y, z, now)
        Native.touch(t.id, t.pitch, t.vel, t.x, t.y, t.z, t.slide)
    }

    private fun gridUp(pid: Int) {
        val t = grid.remove(pid) ?: return
        if (hold) held.add(t) else Native.noteOff(t.id)
    }

    private fun setHold(on: Boolean) {
        hold = on
        if (!on) { for (t in held) Native.noteOff(t.id); held.clear() }
    }

    private fun releaseGrid() {
        for (t in grid.values) Native.noteOff(t.id)
        grid.clear()
    }

    fun releaseAll() {
        releaseGrid()
        for (t in held) Native.noteOff(t.id)
        held.clear()
        for (d in drags.values) d.longTask?.let { handler.removeCallbacks(it) }
        drags.clear()
    }

    // ================================================================== SYNTH
    private fun corePanel(l: Float, t: Float, slot: Int) {
        val b = if (slot == 0) P.CORE_A else P.CORE_B
        val accent = if (slot == 0) Col.amber else Col.sky
        panel(l, t, 330f, 330f, if (slot == 0) "Core A" else "Core B", accent)
        val type = patch.v[b + P.TYPE].toInt().coerceIn(0, 7)
        if (slot == 1) {
            val on = patch.v[P.B_ON] > 0.5f
            button(rect(l + 90f, t + 4f, 70f, 26f), if (on) "On" else "Off", on, accent, 13f) { setP(P.B_ON, if (on) 0f else 1f) }
        }
        choice(rect(l + 12f, t + 38f, 306f, 38f), b + P.TYPE, "Type", accent)
        val mn = Params.macroNames[type]
        val ids = listOf(b + P.TIMBRE, b + P.COLOUR, b + P.SHAPE, b + P.PITCH, b + P.FINE, b + P.LEVEL)
        val labels = listOf(mn[0], mn[1], mn[2], "Pitch", "Fine", "Level")
        for (i in 0 until 6) knob(l + 60f + (i % 3) * 105f, t + 125f + (i / 3) * 100f, ids[i], labels[i], accent, 26f)
        text("Timbre · Colour · Shape", (l + 165f) * u, (t + 318f) * u, 11.5f, Col.dim, Paint.Align.CENTER)
    }

    private fun drawSynth() {
        val t1 = 62f
        corePanel(10f, t1, 0)
        corePanel(350f, t1, 1)
        panel(690f, t1, 200f, 330f, "Blend", Col.violet)
        choice(rect(702f, t1 + 38f, 176f, 38f), P.BL_MODE, "Mode", Col.violet)
        knob(750f, t1 + 125f, P.BL_AMT, null, Col.violet, 26f)
        knob(840f, t1 + 125f, P.NOISE, null, Col.violet, 26f)
        val modeHelp = listOf("A ↔ B crossfade", "A × B ring mod", "A modulates B's phase", "A + B into a folder")
        text(modeHelp[patch.v[P.BL_MODE].toInt().coerceIn(0, 3)], 790 * u, (t1 + 240) * u, 12.5f, Col.sub, Paint.Align.CENTER)
        if (patch.v[P.B_ON] < 0.5f) text("(Core B is off)", 790 * u, (t1 + 262) * u, 12f, Col.dim, Paint.Align.CENTER)

        panel(900f, t1, 370f, 330f, "Amp · Voice", Col.moss)
        knob(960f, t1 + 85f, P.L_RESP, "LPG", Col.moss, 26f)
        knob(1080f, t1 + 85f, P.L_VEL, null, Col.moss, 26f)
        knob(1200f, t1 + 85f, P.V_LEVEL, null, Col.moss, 26f)
        knob(960f, t1 + 200f, P.GLIDE, null, Col.moss, 26f)
        knob(1080f, t1 + 200f, P.SPREAD, null, Col.moss, 26f)
        choice(rect(1140f, t1 + 180f, 118f, 38f), P.G_VOICES, "Voices", Col.moss)
        text("FG1 is the amp envelope", 1085 * u, (t1 + 318) * u, 11.5f, Col.dim, Paint.Align.CENTER)

        val t2 = t1 + 342f
        panel(10f, t2, 560f, 330f - 10f, "Filter", Col.clay)
        val fIds = listOf(P.F_CUT, P.F_RES, P.F_MODE, P.F_TRACK, P.F_DRIVE)
        for (i in fIds.indices) knob(70f + i * 108f, t2 + 100f, fIds[i], null, Col.clay, 28f)
        text("Hold any knob to modulate it · double-tap resets", 290 * u, (t2 + 290) * u, 12f, Col.dim, Paint.Align.CENTER)

        panel(580f, t2, 330f, 320f, "Comb", Col.clay)
        knob(640f, t2 + 100f, P.C_PITCH, "Pitch", Col.clay, 28f)
        knob(745f, t2 + 100f, P.C_FB, "Feedback", Col.clay, 28f)
        knob(850f, t2 + 100f, P.C_MIX, "Mix", Col.clay, 28f)

        panel(920f, t2, 350f, 320f, "Routes", Col.violet)
        var yy = t2 + 50f
        var n = 0
        for (s in patch.slots) if (s.used) {
            if (n >= 11) { text("…", 935 * u, yy * u, 13f, Col.sub); break }
            val via = if (s.via != 0) " × ${Params.sources[s.via]}" else ""
            text("${Params.sources[s.src]}$via → ${destName(s.dst)}", 935 * u, yy * u, 12.5f, Col.text)
            text("${(s.amt * 100).roundToInt()}", 1258 * u, yy * u, 12.5f, Col.violet, Paint.Align.RIGHT)
            yy += 23f; n++
        }
        if (n == 0) text("No modulation yet", 935 * u, yy * u, 13f, Col.sub)
        ctl(rect(920f, t2, 350f, 320f)).tap = { page = 2 }
    }

    // ================================================================== MOD
    private fun drawMod() {
        val t1 = 62f
        val fw = 208f
        for (i in 0 until 6) {
            val l = 10f + i * (fw + 2f)
            val accent = if (i == 0) Col.moss else Col.amber
            panel(l, t1, fw - 4f, 238f, if (i == 0) "FG1 · Amp" else "FG${i + 1}", accent)
            choice(rect(l + 70f, t1 + 4f, fw - 84f, 26f), P.fg(i, P.LOOP), "Loop", accent)
            val ids = listOf(P.fg(i, P.RISE), P.fg(i, P.FALL), P.fg(i, P.SUS), P.fg(i, P.CURVE), P.fg(i, P.TRACK))
            for (k in ids.indices) knob(l + 36f + (k % 3) * 66f, t1 + 78f + (k / 3) * 98f, ids[k], null, accent, 19f)
        }

        val t2 = t1 + 248f
        panel(10f, t2, 220f, 480f, "Chaos", Col.sky)
        for (c in 0 until 2) {
            val y = t2 + 36f + c * 222f
            text("Chaos ${c + 1}", 24 * u, (y + 20) * u, 14f, Col.text, bold = true)
            choice(rect(20f, y + 30f, 200f, 36f), P.ch(c, P.CH_TYPE), "Type", Col.sky)
            knob(70f, y + 112f, P.ch(c, P.CH_RATE), null, Col.sky, 24f)
            knob(170f, y + 112f, P.ch(c, P.CH_CHAR), null, Col.sky, 24f)
        }

        panel(240f, t2, 1030f, 480f, "Matrix  ·  source × via → destination", Col.violet)
        for (i in 0 until NUM_SLOTS) {
            val col = i / 8
            val row = i % 8
            matrixRow(i, 252f + col * 512f, t2 + 38f + row * 54f)
        }
    }

    private fun matrixRow(i: Int, l: Float, t: Float) {
        val s = patch.slots[i]
        text("${i + 1}", (l + 14) * u, (t + 29) * u, 13f, Col.dim, Paint.Align.CENTER)
        val srcNames = Params.sources
        button(rect(l + 30f, t + 4f, 118f, 40f), srcNames[s.src], s.src != 0, Col.violet, 13f) {
            app.pick("Source", srcNames) { k ->
                s.src = k
                if (k == 0) { s.dst = -1; s.via = 0; s.amt = 0f }
                else if (s.dst < 0) {
                    app.pick("Destination", Params.destinations.map { destName(it.id) }) { d -> s.dst = Params.destinations[d].id; if (s.amt == 0f) s.amt = 0.3f; patch.sendSlot(i) }
                }
                patch.sendSlot(i)
            }
        }
        button(rect(l + 152f, t + 4f, 96f, 40f), if (s.via == 0) "× —" else "× ${srcNames[s.via]}", false, size = 12.5f) {
            app.pick("Via (scales the amount)", listOf("None") + srcNames.drop(1)) { k -> s.via = k; patch.sendSlot(i) }
        }
        button(rect(l + 252f, t + 4f, 150f, 40f), if (s.dst < 0) "→ —" else destName(s.dst), false, size = 12.5f) {
            app.pick("Destination", Params.destinations.map { destName(it.id) }) { d -> s.dst = Params.destinations[d].id; if (s.amt == 0f && s.src != 0) s.amt = 0.3f; patch.sendSlot(i) }
        }
        // bipolar amount bar
        val r = rect(l + 406f, t + 4f, 92f, 40f)
        box(r, Col.well, 6f)
        val mid = r.centerX()
        val end = mid + s.amt * r.width() / 2
        fill.color = if (s.used) Col.violet else Col.dim
        canvas.drawRect(min(mid, end), r.top + 6 * u, maxOf(mid, end), r.bottom - 6 * u, fill)
        text("${(s.amt * 100).roundToInt()}", mid, r.centerY() + 5 * u, 13f, Col.text, Paint.Align.CENTER)
        ctl(r).also {
            it.horizontal = true; it.sens = 260 * u; it.lo = -1f; it.hi = 1f
            it.get = { s.amt }
            it.set = { v -> s.amt = v; patch.sendSlot(i) }
            it.dbl = { s.amt = 0f; patch.sendSlot(i) }
            it.long = { patch.slots[i] = Slot(); patch.sendSlot(i) }
        }
    }

    // ================================================================== FX + settings
    private fun drawFx() {
        val t1 = 62f
        panel(10f, t1, 240f, 250f, "Ring mod", Col.clay)
        knob(70f, t1 + 100f, P.RM_FREQ, null, Col.clay, 28f)
        knob(180f, t1 + 100f, P.RM_MIX, null, Col.clay, 28f)
        panel(260f, t1, 570f, 250f, "Tape delay", Col.amber)
        val d = listOf(P.DL_TIME, P.DL_FB, P.DL_WOW, P.DL_TONE, P.DL_MIX)
        for (i in d.indices) knob(320f + i * 110f, t1 + 100f, d[i], null, Col.amber, 28f)
        panel(840f, t1, 430f, 250f, "Reverb", Col.sky)
        val r = listOf(P.RV_SIZE, P.RV_DAMP, P.RV_MIX)
        for (i in r.indices) knob(910f + i * 130f, t1 + 100f, r[i], null, Col.sky, 28f)

        val t2 = t1 + 262f
        panel(10f, t2, 300f, 250f, "Global", Col.moss)
        choice(rect(22f, t2 + 40f, 276f, 38f), P.G_VOICES, "Voices", Col.moss)
        knob(160f, t2 + 150f, P.G_MASTER, null, Col.moss, 30f)

        panel(320f, t2, 470f, 250f, "Touch", Col.amber)
        button(rect(332f, t2 + 40f, 210f, 38f), if (play.touchVel) "Velocity: touch" else "Velocity: fixed", play.touchVel, size = 14f) { play.touchVel = !play.touchVel }
        button(rect(552f, t2 + 40f, 226f, 38f), "Recentre tilt", size = 14f) { app.recalibrateTilt(); if (!play.tilt) app.setTilt(true) }
        knobRaw(400f, t2 + 150f, "Pressure sens", "${(play.pressSens * 100).roundToInt()}%", play.pressSens, false, 0f).also {
            it.get = { play.pressSens }; it.set = { v -> play.pressSens = v }; it.dbl = { play.pressSens = 0.5f }
        }
        text("Pressure comes from finger contact size.", 470 * u, (t2 + 130) * u, 12.5f, Col.sub)
        text("Press flatter for more. The lightest", 470 * u, (t2 + 150) * u, 12.5f, Col.sub)
        text("touch so far sets the zero point.", 470 * u, (t2 + 170) * u, 12.5f, Col.sub)
        button(rect(470f, t2 + 190f, 160f, 34f), "Reset zero point", size = 13f) { zMin = -1f }

        panel(800f, t2, 470f, 250f, "Play page knobs", Col.violet)
        for (i in play.quick.indices) {
            val id = play.quick[i]
            button(rect(812f + (i % 2) * 226f, t2 + 38f + (i / 2) * 50f, 220f, 42f), shortNameLong(id), size = 13f) {
                val choices = Params.all.filter { !it.isChoice }
                app.pick("Knob ${i + 1}", choices.map { destNameOrGlobal(it.id) }) { k -> play.quick[i] = choices[k].id }
            }
        }

        panel(10f, t2 + 262f, 1260f, 194f, "How it works", Col.dim)
        val help = listOf(
            "PLAY: each square is a note. Inside a square, X, Y and pressure are sent per finger (MPE style) as Touch X, Touch Y and Pressure. Slide is how far you've moved sideways.",
            "SYNTH: two cores (A and B) with three macros each, then Blend → filter → comb → low-pass gate. Hold any knob to add modulation to it.",
            "MOD: six function generators (FG1 is the amp). Loop them for LFOs. Very short Rise/Fall times run at audio rate, and Key trk makes them follow the note.",
            "Matrix: source × via → destination. The via source scales the amount, e.g. FG3 × Touch Y → Fold means Y sets how much FG3 folds. Hold an amount bar to clear a row."
        )
        for ((k, h) in help.withIndex()) text(h, 24 * u, (t2 + 300 + k * 34) * u, 13f, Col.sub)
    }

    private fun shortNameLong(id: Int): String {
        val n = destNameOrGlobal(id)
        return if (n.length > 24) n.take(23) + "…" else n
    }

    // ================================================================== touch
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val pid = e.getPointerId(i)
                val x = e.getX(i); val y = e.getY(i)
                if (page == 0 && gridR.contains(x, y)) {
                    gridDown(pid, x, y, pressure(e, i))
                } else {
                    val c = ctls.lastOrNull { it.r.contains(x, y) }
                    if (c != null) {
                        val d = Drag(c, x, y, c.get?.invoke() ?: 0f)
                        c.long?.let { l ->
                            val task = Runnable { if (!d.moved) { d.longDone = true; l(); invalidate() } }
                            d.longTask = task
                            handler.postDelayed(task, 500)
                        }
                        drags[pid] = d
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val pid = e.getPointerId(i)
                    val x = e.getX(i); val y = e.getY(i)
                    if (grid.containsKey(pid)) { gridMove(pid, x, y, pressure(e, i)); continue }
                    val d = drags[pid] ?: continue
                    if (!d.moved && hypot(x - d.x0, y - d.y0) > 10 * u) {
                        d.moved = true
                        d.longTask?.let { handler.removeCallbacks(it) }
                    }
                    val set = d.ctl.set
                    if (d.moved && set != null && !d.longDone) {
                        val delta = if (d.ctl.horizontal) (x - d.x0) else (d.y0 - y)
                        val span = d.ctl.hi - d.ctl.lo
                        set((d.v0 + delta / d.ctl.sens * span).coerceIn(d.ctl.lo, d.ctl.hi))
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pid = e.getPointerId(e.actionIndex)
                if (grid.containsKey(pid)) gridUp(pid)
                drags.remove(pid)?.let { d ->
                    d.longTask?.let { handler.removeCallbacks(it) }
                    if (!d.moved && !d.longDone) {
                        val now = SystemClock.uptimeMillis()
                        val dbl = d.ctl.dbl
                        if (dbl != null && lastTapCtl == d.ctl.r && now - lastTapTime < 320) { dbl(); lastTapCtl = null }
                        else { d.ctl.tap?.invoke(); lastTapCtl = d.ctl.r; lastTapTime = now }
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                releaseGrid()
                for (d in drags.values) d.longTask?.let { handler.removeCallbacks(it) }
                drags.clear()
            }
        }
        invalidate()
        return true
    }
}
