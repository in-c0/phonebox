package ambient.voice.android

import ambient.voice.Phase
import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The one screen: an orb that shows the assistant's state (with the state in words under it), who is awake,
 * the draft, and one switch. Diagnostics stay out of sight: long-press the orb to show them.
 */
class AmbientActivity : Activity() {
    private lateinit var orb: Orb
    private lateinit var who: TextView
    private lateinit var state: TextView
    private lateinit var draft: TextView
    private lateinit var heard: TextView
    private lateinit var status: TextView
    private lateinit var toggle: TextView
    private lateinit var log: TextView
    private lateinit var allow: TextView
    private lateinit var tape: TextView
    private lateinit var face: Typeface
    private val listener: (AmbientState.Snapshot) -> Unit = { s -> runOnUiThread { render(s) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.installCrashHandler()
        // Gowun Dodum (OFL), subset to the fixed UI words; dynamic text (draft, what was heard) uses the system face
        face = runCatching { resources.getFont(net.oxog.phonebox.ambient.R.font.gowun_ui) }.getOrDefault(Typeface.DEFAULT)
        window.statusBarColor = BG; window.navigationBarColor = BG
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG); setPadding(dp(24), dp(36), dp(24), dp(24)); gravity = Gravity.CENTER_HORIZONTAL }
        // version, big: Ji has to be able to see at a glance which build is running
        val version = text(26f, Color.WHITE, ui = true).apply {
            text = "v${net.oxog.phonebox.ambient.BuildConfig.VERSION_NAME}"; gravity = Gravity.CENTER
            typeface = Typeface.create(face, Typeface.BOLD)
        }
        status = text(13f, MUTED).apply { gravity = Gravity.CENTER; setOnLongClickListener { askMacAddress(); true } }
        orb = Orb(this).apply { setOnLongClickListener { log.visibility = if (log.visibility == View.VISIBLE) View.GONE else View.VISIBLE; true } }
        who = text(28f, Color.WHITE, ui = true).apply { gravity = Gravity.CENTER }
        state = text(14f, MUTED, ui = true).apply { gravity = Gravity.CENTER }
        heard = text(15f, MUTED).apply { gravity = Gravity.CENTER; maxLines = 2 }
        draft = text(17f, Color.WHITE).apply { setPadding(dp(16), dp(14), dp(16), dp(14)); setBackgroundColor(CARD); visibility = View.GONE }
        toggle = text(16f, Color.BLACK, ui = true).apply {
            gravity = Gravity.CENTER; setPadding(dp(32), dp(14), dp(32), dp(14))
            setOnClickListener { if (AmbientState.now.running) stopService(Intent(context, AmbientService::class.java)) else startAmbient() }
        }
        // One-time Android switch so updates install themselves; hidden once it is on.
        allow = text(13f, Color.WHITE, ui = true).apply {
            text = "업데이트가 알아서 깔리게 한 번만 허용해 주세요  ›"; gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(CARD)
            setOnClickListener { startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName"))) }
        }
        // Test recording: off until the owner turns it on, and it only changes when she taps it. System face (the UI font is a subset).
        tape = text(13f, MUTED).apply {
            gravity = Gravity.CENTER; setPadding(dp(16), dp(10), dp(16), dp(10)); setBackgroundColor(CARD)
            setOnClickListener {
                val p = getSharedPreferences("ambient-voice", MODE_PRIVATE)
                p.edit().putBoolean("tape", !p.getBoolean("tape", false)).apply(); renderTape()
            }
        }
        log = text(11f, 0xFF5C6370.toInt()).apply { maxLines = 40; visibility = View.GONE } // diagnostics: long-press the orb
        root.addView(version, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        root.addView(orb, LinearLayout.LayoutParams(dp(240), dp(240)).apply { topMargin = dp(20) })
        root.addView(who, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        root.addView(state, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(2) })
        root.addView(heard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        root.addView(draft, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        root.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        root.addView(allow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        root.addView(tape, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })
        renderTape()
        root.addView(toggle, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        root.addView(log, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })
        setContentView(root)
    }

    override fun onStart() { super.onStart(); AmbientState.listen(listener) }
    override fun onStop() { AmbientState.unlisten(listener); super.onStop() }

    override fun onPause() { visible = false; super.onPause() }

    override fun onResume() {
        super.onResume()
        visible = true
        // an update may be waiting for Android's one-time confirmation: check now, while we may show it
        Thread { runCatching { Updater.check(this) } }.start()
        allow.visibility = if (Updater.canInstall(this)) View.GONE else View.VISIBLE
        if (intent?.getBooleanExtra("autostart", false) == true && !AmbientState.now.running) { intent.removeExtra("autostart"); startAmbient() }
    }

    private fun renderTape() {
        val on = getSharedPreferences("ambient-voice", MODE_PRIVATE).getBoolean("tape", false)
        tape.text = if (on) "테스트 녹음 보내는 중 · 켠 뒤 90초와 깨어 있는 동안의 소리 · 탭하면 꺼요" else "테스트 녹음 보내기: 꺼짐 · 탭하면 켜요"
        tape.setTextColor(if (on) Color.WHITE else MUTED)
    }

    private fun render(s: AmbientState.Snapshot) {
        orb.phase = if (s.running) s.phase else null
        who.text = when {
            !s.running -> "Ambient"
            s.phase == Phase.SLEEPING -> "자비스 · 클로드 · 지피티 · 메타"
            else -> s.assistant ?: ""
        }
        who.textSize = if (s.running && s.phase == Phase.SLEEPING) 17f else 28f
        state.text = when {
            !s.running -> "꺼져 있어요"
            else -> when (s.phase) {
                Phase.SLEEPING -> "이름을 부르면 깨어나요"
                Phase.VERIFYING -> "부른 건지 확인 중"
                Phase.LISTENING -> "듣는 중"
                Phase.CONFIRMING -> "이렇게요?"
                Phase.THINKING -> "생각 중"
            }
        }
        heard.text = if (s.running && s.phase != Phase.SLEEPING) s.heard else ""
        draft.visibility = if (s.draft.isNotBlank()) View.VISIBLE else View.GONE
        draft.text = s.draft
        status.text = listOf(s.model, s.bridge).filter { it.isNotBlank() }.joinToString("\n")
        toggle.text = if (s.running) "끄기" else "켜기"
        toggle.setBackgroundColor(if (s.running) 0xFF2A2F3A.toInt() else ACCENT)
        toggle.setTextColor(if (s.running) Color.WHITE else Color.BLACK)
        log.text = s.log.joinToString("\n")
    }

    private fun startAmbient() {
        // Microphone (and notifications on Android 13+) only. Weather uses Sydney unless location was granted elsewhere.
        val need = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) { requestPermissions(need.toTypedArray(), 1); return }
        startForegroundService(Intent(this, AmbientService::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, AmbientService::class.java))
        } else state.text = "마이크를 허용해야 이름을 들을 수 있어요"
    }

    private fun askMacAddress() {
        val prefs = getSharedPreferences("ambient-voice", Context.MODE_PRIVATE)
        val input = EditText(this).apply { setText(prefs.getString("bridge.base", "http://")) }
        AlertDialog.Builder(this).setTitle("맥 주소 (자동으로 못 찾을 때만)").setView(input)
            .setPositiveButton("저장") { _, _ -> prefs.edit().putString("bridge.base", input.text.toString().trim().trimEnd('/')).apply() }
            .setNegativeButton("취소", null).show()
    }

    private fun text(size: Float, color: Int, ui: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color); if (ui) typeface = face
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** Dim ember asleep, slow amber pulse while checking a wake, cyan breath listening, violet asking "이렇게요?", orbiting while thinking. */
    class Orb(ctx: Context) : View(ctx) {
        var phase: Phase? = null
            set(v) { field = v; if (v == null) anim.pause() else if (anim.isPaused) anim.resume(); invalidate() }
        private var t = 0f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4000; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
        }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); anim.start(); if (phase == null) anim.pause() }
        override fun onDetachedFromWindow() { anim.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(c: Canvas) {
            val cx = width / 2f; val cy = height / 2f; val r = minOf(cx, cy) * 0.62f
            val wave = sin(2 * PI * t).toFloat()
            val (color, scale, glow) = when (phase) {
                null -> Triple(0xFF2A2E36.toInt(), 0.8f, 0.0f)
                Phase.SLEEPING -> Triple(0xFF39414F.toInt(), 0.82f + 0.02f * wave, 0.15f)
                Phase.VERIFYING -> Triple(0xFFFFB547.toInt(), 0.92f + 0.04f * sin(2 * PI * t * 4).toFloat(), 0.6f) // 1 Hz pulse
                Phase.LISTENING -> Triple(0xFF4FE3FF.toInt(), 1.0f + 0.06f * wave, 0.9f)
                Phase.CONFIRMING -> Triple(0xFFB98CFF.toInt(), 1.0f + 0.04f * sin(2 * PI * t * 2).toFloat(), 0.8f)
                Phase.THINKING -> Triple(0xFF7CF2C3.toInt(), 0.95f, 0.7f)
            }
            if (glow > 0) {
                paint.shader = RadialGradient(cx, cy, r * 1.7f, (color and 0x00FFFFFF) or ((glow * 120).toInt() shl 24), 0, Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, r * 1.7f, paint)
            }
            paint.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * scale * 1.4f, Color.WHITE, color, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, r * scale, paint)
            paint.shader = null
            if (phase == Phase.THINKING) {
                paint.color = Color.WHITE
                for (i in 0 until 3) {
                    val a = 2 * PI * (t * 2 + i / 3.0)
                    c.drawCircle(cx + (r * 1.25f * cos(a)).toFloat(), cy + (r * 1.25f * sin(a)).toFloat(), r * 0.06f, paint)
                }
            }
        }
    }

    companion object {
        @Volatile var visible = false
        private const val BG = 0xFF0B0D12.toInt()
        private const val CARD = 0xFF161A22.toInt()
        private const val MUTED = 0xFF8A93A6.toInt()
        private const val ACCENT = 0xFF4FE3FF.toInt()
    }
}
