package com.tinyterra.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Surface
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class MainActivity : Activity(), SensorEventListener {

    var patch: Patch = Patch.init()
    var play = PlaySettings()
    val status = FloatArray(20)
    private lateinit var view: TerraView
    private val ui = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() { Native.status(status); view.invalidate(); ui.postDelayed(this, 33) }
    }
    private val presetDir by lazy { File(filesDir, "presets").apply { mkdirs() } }
    private val autosave by lazy { File(filesDir, "autosave.json") }

    // tilt
    private var sensors: SensorManager? = null
    private var tiltX0 = 0f
    private var tiltY0 = 0f
    private var calibrate = true
    var tiltNow = floatArrayOf(0f, 0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Native.start()
        thread { Native.warmup() }
        try {
            if (autosave.exists()) {
                val o = JSONObject(autosave.readText())
                o.optJSONObject("patch")?.let { patch = Patch.fromJson(it) }
                o.optJSONObject("play")?.let { play = PlaySettings.fromJson(it) }
            } else patch = Factory.all[1].copy()
        } catch (_: Exception) { patch = Factory.all[1].copy() }
        patch.sendAll()
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager?
        view = TerraView(this)
        setContentView(view)
        hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (play.tilt) startTilt()
        ui.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(ticker)
        stopTilt()
        view.releaseAll()
        saveState()
    }

    override fun onDestroy() { super.onDestroy(); if (isFinishing) Native.stop() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideSystemBars() }

    private fun saveState() {
        try {
            autosave.writeText(JSONObject().apply { put("patch", patch.toJson()); put("play", play.toJson()) }.toString())
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    // ------------------------------------------------------------------ dialogs
    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    fun pick(title: String, items: List<String>, onPick: (Int) -> Unit) {
        dialog().setTitle(title).setItems(items.toTypedArray()) { _, i -> onPick(i); view.invalidate() }.show()
    }

    fun ask(title: String, initial: String, onOk: (String) -> Unit) {
        val e = EditText(this).apply { setText(initial); inputType = InputType.TYPE_CLASS_TEXT; setSelectAllOnFocus(true) }
        dialog().setTitle(title).setView(e)
            .setPositiveButton("OK") { _, _ -> val s = e.text.toString().trim(); if (s.isNotEmpty()) onOk(s) }
            .setNegativeButton("Cancel", null).show()
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ presets
    private fun userPresets(): List<File> = (presetDir.listFiles { f -> f.name.endsWith(".json") } ?: arrayOf()).sortedBy { it.name.lowercase() }
    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9 _.-]"), "_").take(40)

    fun load(p: Patch) {
        Native.panic()
        patch = p.copy()
        patch.sendAll()
        view.invalidate()
    }

    fun presetMenu() {
        val factory = Factory.all
        val user = userPresets()
        val names = factory.map { "★ ${it.name}" } + user.map { it.name.removeSuffix(".json") }
        dialog().setTitle("Patches")
            .setItems(names.toTypedArray()) { _, i ->
                try {
                    if (i < factory.size) load(factory[i])
                    else load(Patch.fromJson(JSONObject(user[i - factory.size].readText())))
                } catch (e: Exception) { toast("Could not load: ${e.message}") }
            }
            .setPositiveButton("Save as…") { _, _ ->
                ask("Save patch as", patch.name) { n ->
                    patch.name = n
                    try { File(presetDir, safeName(n) + ".json").writeText(patch.toJson().toString(2)); toast("Saved \"$n\"") }
                    catch (e: Exception) { toast("Save failed: ${e.message}") }
                    view.invalidate()
                }
            }
            .setNeutralButton("Delete…") { _, _ ->
                if (user.isEmpty()) toast("No saved patches yet")
                else pick("Delete which patch?", user.map { it.name.removeSuffix(".json") }) { j ->
                    dialog().setTitle("Delete \"${user[j].name.removeSuffix(".json")}\"?")
                        .setPositiveButton("Delete") { _, _ -> user[j].delete() }
                        .setNegativeButton("Cancel", null).show()
                }
            }
            .setNegativeButton("Init") { _, _ -> load(Patch.init()) }
            .show()
    }

    // ------------------------------------------------------------------ Scala files
    fun openScala() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "*/*" }
        try { startActivityForResult(i, 42) } catch (e: Exception) { toast("No file picker available") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 42 || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            val text = contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            val sc = Scale.parseScala(text, uri.lastPathSegment ?: "Scala")
            play.custom = sc
            play.scale = -1
            toast("Loaded ${sc.name} (${sc.size} notes)")
            view.invalidate()
        } catch (e: Exception) { toast("Not a Scala file: ${e.message}") }
    }

    // ------------------------------------------------------------------ tilt
    fun setTilt(on: Boolean) {
        play.tilt = on
        if (on) startTilt() else { stopTilt(); Native.setTilt(0f, 0f); tiltNow = floatArrayOf(0f, 0f) }
    }
    fun recalibrateTilt() { calibrate = true }

    private fun startTilt() {
        val sm = sensors ?: return
        val s = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        calibrate = true
        sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
    }
    private fun stopTilt() { sensors?.unregisterListener(this) }

    @Suppress("DEPRECATION")
    override fun onSensorChanged(e: SensorEvent) {
        val ax = e.values[0]; val ay = e.values[1]
        val rot = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: 0 else windowManager.defaultDisplay.rotation
        // gravity in screen coordinates (x right, y up)
        val (sx, sy) = when (rot) {
            Surface.ROTATION_90 -> Pair(-ay, ax)
            Surface.ROTATION_180 -> Pair(-ax, -ay)
            Surface.ROTATION_270 -> Pair(ay, -ax)
            else -> Pair(ax, ay)
        }
        val tx = -sx / 9.81f
        val ty = sy / 9.81f
        if (calibrate) { tiltX0 = tx; tiltY0 = ty; calibrate = false }
        // about 30 degrees of tilt reaches full scale
        val x = ((tx - tiltX0) * 2f).coerceIn(-1f, 1f)
        val y = ((ty - tiltY0) * 2f).coerceIn(-1f, 1f)
        tiltNow = floatArrayOf(x, y)
        Native.setTilt(x, y)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        dialog().setTitle("Quit TinyTerra?").setPositiveButton("Quit") { _, _ -> finish() }.setNegativeButton("Stay", null).show()
    }
}
