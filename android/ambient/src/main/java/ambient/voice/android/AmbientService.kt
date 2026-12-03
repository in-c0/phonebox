package ambient.voice.android

import net.oxog.phonebox.ambient.R
import ambient.AndroidSessionStore
import ambient.SessionBook
import ambient.voice.Conductor
import ambient.voice.Fx
import ambient.voice.Phase
import ambient.voice.Profiles
import ambient.voice.WakeVerifier
import ambient.voice.WhisperRun
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.annotation.RequiresApi
import java.util.Calendar
import java.util.concurrent.Executors

/** Loudness of a cut in dBFS, for diagnostics. */
object Levels {
    fun rmsDb(a: ShortArray): Double { var s = 0.0; for (v in a) { val x = v / 32768.0; s += x * x }; return 10 * Math.log10(s / maxOf(a.size, 1) + 1e-12) }
    fun peakDb(a: ShortArray): Double { var m = 0; for (v in a) m = maxOf(m, Math.abs(v.toInt())); return 20 * Math.log10(m / 32768.0 + 1e-6) }
}

/** What the screen shows; written on the main thread by the service. */
object AmbientState {
    data class Snapshot(
        val running: Boolean = false, val phase: Phase = Phase.SLEEPING, val assistant: String? = null,
        val draft: String = "", val heard: String = "", val bridge: String = "", val model: String = "", val log: List<String> = emptyList(),
    )
    @Volatile var now = Snapshot(); private set
    private val listeners = LinkedHashSet<(Snapshot) -> Unit>()
    fun update(f: (Snapshot) -> Snapshot) { now = f(now); listeners.toList().forEach { it(now) } }
    fun listen(l: (Snapshot) -> Unit) { listeners += l; l(now) }
    fun unlisten(l: (Snapshot) -> Unit) { listeners -= l }
    fun log(line: String) = update { s -> s.copy(log = (listOf(line) + s.log).take(40)) }
}

/**
 * The always-on part. Foreground service of type microphone (Android requires it to be started
 * while the app is on screen; after a reboot the owner opens Ambient once). All decisions are made by
 * [Conductor]; this class only turns its effects into audio, network and UI updates.
 */
@RequiresApi(26)
class AmbientService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val net = Executors.newCachedThreadPool()
    private lateinit var conductor: Conductor
    private lateinit var mouth: Mouth
    private lateinit var dictation: Dictation
    private lateinit var bridge: BridgeClient
    private lateinit var profilesStore: ProfileStore
    private var ears: Ears? = null
    @Volatile private var whisper: Whisper? = null
    private val confirmIo = Executors.newSingleThreadExecutor()
    private var listening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Diag.installCrashHandler()
        startForegroundCompat()
        val prefs = getSharedPreferences("ambient-voice", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("on", true).apply()
        profilesStore = ProfileStore(prefs)
        bridge = BridgeClient(this, prefs) { l -> main.post { AmbientState.log(l) } }
        val book = try { SessionBook(AndroidSessionStore.create(this)) } catch (e: Exception) {
            Diag.event("store failed: ${e.message}"); AmbientState.log("초안 저장소를 못 열어서 이번엔 메모리에만 둬요"); SessionBook()
        }
        conductor = Conductor(profilesStore.load(Profiles.DEFAULTS), book, profilesStore.loadEta(), System::currentTimeMillis,
            { Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) } }, bridge::availability)
        val logMain: (String) -> Unit = { l -> Diag.event(l); main.post { AmbientState.log(l) } }
        mouth = Mouth(this, logMain) { apply(conductor.spoken()); resumeDictation() }
        dictation = Dictation(this, logMain, onFinal = { t ->
            AmbientState.update { it.copy(heard = t) }
            Diag.event("utterance \"$t\" cmd=${ambient.voice.Commands.parse(t)::class.simpleName}") // Ji agreed 2026-12-02: awake transcripts verbatim
            apply(conductor.utterance(t, echo = mouth.isSpeaking))
        }, onPartial = { t -> AmbientState.update { it.copy(heard = "$t…") } })
        AmbientState.update { it.copy(running = true) }
        Diag.event("start · recognizer=${dictation.available()} · model=${VoskModels.ready(this)} · installs=${Updater.canInstall(this)}")
        net.execute { Diag.flush("start", force = true) }
        bridge.discover()
        main.post(upkeep)
        main.post(ticker)
        main.post(bridgePoll)
        io.execute { loadEars() }
    }

    private fun loadEars() {
        // Whisper loads in parallel with Vosk, on the thread that runs every transcription, so the first wake or
        // dictated line can never reach it half-loaded (0.2.4 lost the first dictation that way, ~17 s after start).
        confirmIo.execute {
            val t0 = System.nanoTime()
            whisper = Whisper.load(this) { pct -> main.post { AmbientState.update { it.copy(model = "정확도 모델 받는 중 $pct%") } } }
            Diag.event("confirmer=${whisper != null} load=${(System.nanoTime() - t0) / 1_000_000}ms cpu=${Whisper.cpu.trim()}")
            main.post { when {
                whisper == null -> AmbientState.update { it.copy(model = "정확도 모델은 Wi-Fi에서 다시 받을게요") }
                ears != null -> AmbientState.update { it.copy(model = "") }
            } }
        }
        try {
            val dir = VoskModels.ensure(this) { pct -> main.post { AmbientState.update { it.copy(model = "처음 한 번, 이름 듣기 모델 받는 중 $pct%") } } }
            val grammar = ambient.voice.WakeGrammar.json(assets.open("wake-fillers.txt").bufferedReader().readLines())
            val prefs = getSharedPreferences("ambient-voice", MODE_PRIVATE)
            val tape = ambient.voice.TestTape({ prefs.getBoolean("tape", false) }) { t -> net.execute {
                val ok = Diag.postAudio(t.reason, t.startedAtMs, t.pcm)
                Diag.event("tape ${t.reason} ${t.pcm.size / 16_000}s " + if (ok) "uploaded" else "upload failed")
            } }
            val e = Ears(dir, grammar, { conductor.profiles }, { mouth.isSpeaking },
                onProvisional = { p -> tape.wake(); main.post { Diag.event("wake? ${p.id}"); apply(conductor.wake(p.id)) } },
                onWindow = { p, w -> confirmIo.execute { val v = WakeVerifier.judge(w, p, whisper); main.post {
                    Diag.event((if (v is ambient.voice.Verdict.Reject) "reject: ${Diag.mask(v.reason)}" else "accept") +
                        " · " + w.words.joinToString(" ") { "${Diag.mask(it.text)}(${"%.2f".format(it.conf)}@${"%.1f".format(it.start)})" } +
                        " · hit ${"%.1f".format(w.hitStart)}-${"%.1f".format(w.hitEnd)} self=${w.selfSpeaking}")
                    net.execute { Diag.flush("wake", force = true) }
                    if (v is ambient.voice.Verdict.Reject) AmbientState.log("창: " + w.words.joinToString(" ") { "${it.text}(${"%.1f".format(it.conf)})" }.ifBlank { "(빈 결과)" })
                    apply(conductor.verified(v))
                } } },
                heard = { t -> if (t.isNotBlank()) main.post { if (conductor.phase != Phase.SLEEPING) AmbientState.log("들은 것: $t") } },
                onQuiet = { w -> confirmIo.execute {
                    val v = WakeVerifier.judgeQuiet(w, whisper)
                    if (v is ambient.voice.Verdict.Accept) { tape.wake(); main.post { Diag.event("onset wake ${v.profileId}"); apply(conductor.wakeConfirmed(v)) } }
                } },
                tape = tape,
                note = { l -> Diag.event(l) },
                onDeaf = { why -> main.post { AmbientState.update { it.copy(model = when (why) {
                    ambient.voice.MicWatch.Reason.SILENCED_BY_SYSTEM -> "다른 앱이 마이크를 쓰는 중이라 지금은 못 들어요"
                    ambient.voice.MicWatch.Reason.READ_FAILED -> "마이크를 못 열었어요 · 껐다 켜 주세요"
                    null -> ""
                }) } } })
            main.post { ears = e; if (whisper != null) AmbientState.update { it.copy(model = "") }; if (!listening) e.start() }
        } catch (e: Exception) {
            Diag.event("vosk load failed: ${e.message}"); main.post { AmbientState.update { it.copy(model = "이름 듣기 모델을 못 받았어요 · 껐다 켜면 다시 시도해요") } }
        }
    }

    private var lastBridge = ""
    private val upkeep = object : Runnable {
        override fun run() {
            net.execute {
                val line = runCatching { Updater.check(this@AmbientService) }.getOrElse { "업데이트 확인 실패: ${it.message}" }
                if (line != null) { Diag.event(line); main.post { AmbientState.log(line) } }
                Diag.flush()
            }
            main.postDelayed(this, 60 * 60_000L)
        }
    }

    private val ticker = object : Runnable { override fun run() { apply(conductor.tick()); main.postDelayed(this, 1000) } }
    private val bridgePoll = object : Runnable {
        override fun run() {
            net.execute {
                bridge.refresh()
                val st = bridge.status()
                if (st != lastBridge) { lastBridge = st; Diag.event("bridge: $st") }
                Diag.flush()
                main.post { AmbientState.update { it.copy(bridge = st) } }
            }
            main.postDelayed(this, 30_000)
        }
    }

    /** Execute the conductor's effects. Main thread. */
    private fun apply(fx: List<Fx>) {
        for (f in fx) when (f) {
            is Fx.Play -> mouth.play(f.earcon)
            is Fx.Say -> { dictation.stop(); mouth.say(f.text, f.voice) }
            is Fx.ThinkLoop -> mouth.thinkLoop(f.on)
            is Fx.Listen -> setListening(f.on)
            Fx.DiscardWakeAudio -> Unit // Ears already dropped the window; nothing was stored
            is Fx.Log -> { AmbientState.log(f.line); Diag.event(Diag.mask(f.line)) }
            is Fx.SaveProfile -> profilesStore.save(f.profile)
            is Fx.FetchWeather -> {
                val korean = conductor.current?.voice?.lang?.startsWith("en") != true
                net.execute { val r = Weather.fetch(this, f.dayOffset, korean); main.post { apply(conductor.weather(r)) } }
            }
            is Fx.Ask -> net.execute {
                val r = bridge.ask(f.profile, f.submissionId, f.text, f.conversation, f.handoff) { main.post { apply(conductor.brainReceived(f.submissionId)) } }
                main.post {
                    apply(when (r) {
                        is BrainResult.Accepted -> conductor.brainReply(f.submissionId, r.text, r.conversationId)
                        is BrainResult.Rejected -> conductor.brainFailed(f.submissionId, true, r.reason)
                        is BrainResult.Uncertain -> conductor.brainFailed(f.submissionId, false, r.reason)
                    })
                    profilesStore.saveEta(conductor.etaSnapshot())
                }
            }
            is Fx.Reconcile -> net.execute {
                Thread.sleep(3000)
                val (outcome, res, conv) = bridge.reconcile(f.submissionId)
                main.post {
                    apply(if (res is BrainResult.Rejected) conductor.brainFailed(f.submissionId, true, res.reason)
                    else conductor.reconciled(f.submissionId, outcome, (res as? BrainResult.Accepted)?.text, conv))
                }
            }
        }
        AmbientState.update { it.copy(phase = conductor.phase, assistant = conductor.current?.display, draft = conductor.draft().orEmpty()) }
    }

    /** One microphone owner at a time: Vosk while asleep, the phone recogniser while awake. */
    private fun setListening(on: Boolean) {
        listening = on
        val e = ears; val w = whisper
        if (e != null && w != null) {
            // Whisper dictation on the phone: the mic never changes hands, no system recogniser, no language packs
            var seg0: ambient.voice.Segmenter? = null
            val drop: (String) -> Unit = { why -> main.post { Diag.event("dropped: $why") } }
            seg0 = if (on) ambient.voice.Segmenter(selfSpeaking = { mouth.isSpeaking }, onDrop = drop) { seg ->
                val room = seg0?.roomDb ?: Double.NaN
                confirmIo.execute {
                    val dur = seg.size / 16_000.0
                    val probs = w.vadProbs(seg)
                    val speech = if (probs == null) seg else ambient.voice.SpeechSpans.trim(seg, probs)
                    // numbers only (no audio, no words): how loud the cut was against the room, and how much of it was speech
                    val levels = "cut ${"%.1f".format(dur)}s rms ${"%.0f".format(Levels.rmsDb(seg))} peak ${"%.0f".format(Levels.peakDb(seg))} room ${"%.0f".format(room)} dB" +
                        (if (probs != null) " · speech ${"%.2f".format(ambient.voice.SpeechSpans.speechSec(probs, seg.size))}s" else " · no VAD")
                    if (speech == null) { main.post { Diag.event("skipped (no speech) · $levels") }; return@execute }
                    val t = w.dictate(speech)?.trim().orEmpty().replace(Regex("^[.?!,\\s]+|[\\s]+$"), "")
                    if (t.isNotEmpty() && !t.all { it == '?' || it == '.' || it == ' ' }) main.post {
                        AmbientState.update { it.copy(heard = t) }
                        Diag.event("utterance \"$t\" cmd=${ambient.voice.Commands.parse(t)::class.simpleName} (whisper ${w.lastMs}ms/${"%.1f".format(w.lastSec)}s · $levels)" + (if (w.lastRaw.trim() != t) " raw=\"${w.lastRaw.take(160)}\"" else "")) // Ji agreed 2026-12-02: awake transcripts verbatim
                        apply(conductor.utterance(t, echo = false))
                    } else main.post { Diag.event("dropped (noise/loop) raw=\"${w.lastRaw.take(160)}\" · $levels") }
                }
            } else null
            e.dictation = seg0
            if (!on) e.start()
            return
        }
        if (on) { ears?.stop(); resumeDictation() }
        else { dictation.stop(); ears?.start() }
    }

    private fun resumeDictation() {
        if (ears?.dictation != null) return // Whisper dictation runs inside Ears
        if (listening && !mouth.isSpeaking && conductor.phase != Phase.SLEEPING) dictation.start(conductor.current?.voice?.lang ?: "ko")
        if (conductor.phase == Phase.SLEEPING && !listening) ears?.start()
    }

    override fun onDestroy() {
        getSharedPreferences("ambient-voice", Context.MODE_PRIVATE).edit().putBoolean("on", false).apply()
        Diag.event("stop"); Thread { Diag.flush("stop", force = true) }.start()
        main.removeCallbacksAndMessages(null)
        ears?.close(); dictation.stop(); mouth.shutdown(); io.shutdownNow(); net.shutdownNow(); confirmIo.shutdownNow(); whisper?.close()
        AmbientState.update { AmbientState.Snapshot() }
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ambient", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, AmbientActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_ambient_glyph)
            .setContentTitle("Ambient 대기 중").setContentText("이름을 부르면 깨어나요 · 이름 듣기는 폰 안에서만")
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, n)
    }

    companion object {
        private const val CHANNEL = "ambient"
        private const val ID = 4711
    }
}
