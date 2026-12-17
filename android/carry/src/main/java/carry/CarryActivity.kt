package carry

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.*
import android.provider.Settings
import android.widget.*

/** Settings and measuring, behind a long press on the face. System widgets only. */
class CarryActivity : Activity() {
    private lateinit var state: TextView; private lateinit var get: Button
    private val ui = Handler(Looper.getMainLooper())
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val prefs = getSharedPreferences("carry", MODE_PRIVATE); val pad = (20 * resources.displayMetrics.density).toInt()
        val v = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 3, pad, pad) }
        fun button(t: String, f: () -> Unit) = Button(this).apply { text = t; setOnClickListener { f() }; v.addView(this) }
        v.addView(TextView(this).apply { text = "Carry settings"; textSize = 22f })
        state = TextView(this).apply { textSize = 15f; setPadding(0, pad / 2, 0, pad / 2) }; v.addView(state)
        button("1. Allow microphone and notifications") { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO) + if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray(), 1) }
        button("2. Turn on Carry in Accessibility") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        get = button("3. Download models (3.4 GB)") { Fetch.start(this) }
        button("4. Use the side button: choose Carry as digital assistant") { runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) } }
        button("5. Let Carry update itself: allow installing") { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) }
        button("Update now") { if (Update.allowed(this)) Update.check(this, now = true) else Toast.makeText(this, "Allow installing first (button 5)", Toast.LENGTH_LONG).show() }
        v.addView(Switch(this).apply { text = "Update by itself on Wi-Fi"; isChecked = Update.on(this@CarryActivity); setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("updates", on).apply() } })
        v.addView(Switch(this).apply { text = "Captions at the bottom while you speak"; isChecked = prefs.getBoolean("captions", true); setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("captions", on).apply() } })
        button("Talk / Stop") { if (CarryService.busy) CarryService.stopCommand() else CarryService.press(this) }
        button("Share a report (includes what you said to Carry)") { startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, Diary.report(this)), null)) }
        button("Measure speed on this phone") { CarryService.bench("") }
        v.addView(Switch(this).apply { text = "Battery Saver: unload the model after each use"; isChecked = prefs.getBoolean("saver", false); setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("saver", on).commit(); CarryService.replan() } })
        val langs = listOf("auto" to "Language: Korean or English, automatic", "ko" to "Language: Korean only", "en" to "Language: English only")
        lateinit var lang: Button; lang = button("") { val k = (langs.indexOfFirst { it.first == (prefs.getString("speech", null) ?: "auto") } + 1) % langs.size; prefs.edit().putString("speech", langs[k].first).apply(); lang.text = langs[k].second }
        lang.text = langs.first { it.first == (prefs.getString("speech", null) ?: "auto") }.second
        setContentView(ScrollView(this).apply { addView(v) })
    }
    override fun onResume() { super.onResume(); Update.screen = this; CarryService.start(this); tick.run() }
    override fun onPause() { ui.removeCallbacks(tick); super.onPause() }
    override fun onStop() { super.onStop(); if (Update.screen === this) { Update.screen = null; Update.check(this) } }
    override fun onRequestPermissionsResult(c: Int, p: Array<out String>, r: IntArray) { CarryService.start(this) }
    private val tick = object : Runnable { override fun run() {
        val have = Model.entries.filter { it.ready(this@CarryActivity) }
        get.isEnabled = have.size < Model.entries.size && !Fetch.running
        state.text = listOf(CarryService.status, "Accessibility: ${if (Hands.on != null) "on" else "off"}", "Models: ${have.size} of ${Model.entries.size}", Fetch.line, Update.line).filter { it.isNotEmpty() }.joinToString("\n")
        ui.postDelayed(this, 500)
    } }
}
