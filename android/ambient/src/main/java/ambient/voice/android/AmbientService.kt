package ambient.voice.android

import ambient.AndroidSessionStore
import ambient.SessionBook
import ambient.voice.Conductor
import ambient.voice.Fx
import ambient.voice.Phase
import ambient.voice.Profiles
import ambient.voice.WakeVerifier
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
    private var listening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForegroundCompat()
        val prefs = getSharedPreferences("ambient-voice", Context.MODE_PRIVATE)
        profilesStore = ProfileStore(prefs)
        bridge = BridgeClient(this, prefs) { l -> main.post { AmbientState.log(l) } }
        val book = try { SessionBook(AndroidSessionStore.create(this)) } catch (e: Exception) {
            AmbientState.log("⚠ 암호화 저장소 실패 → 메모리만 사용: ${e.message}"); SessionBook()
        }
        conductor = Conductor(profilesStore.load(Profiles.DEFAULTS), book, profilesStore.loadEta(), System::currentTimeMillis,
            { Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) } }, bridge::availability)
        val logMain: (String) -> Unit = { l -> main.post { AmbientState.log(l) } }
        mouth = Mouth(this, logMain) { apply(conductor.spoken()); resumeDictation() }
        dictation = Dictation(this, logMain, onFinal = { t ->
            AmbientState.update { it.copy(heard = t) }
            apply(conductor.utterance(t, echo = mouth.isSpeaking))
        }, onPartial = { t -> AmbientState.update { it.copy(heard = "$t…") } })
        AmbientState.update { it.copy(running = true) }
        bridge.discover()
        main.post(ticker)
        main.post(bridgePoll)
        io.execute { loadEars() }
    }

    private fun loadEars() {
        try {
            val dir = VoskModels.ensure(this) { pct -> main.post { AmbientState.update { it.copy(model = "음성 모델 받는 중 $pct%") } } }
            val e = Ears(dir, { conductor.profiles }, { mouth.isSpeaking },
                onProvisional = { p -> main.post { apply(conductor.wake(p.id)) } },
                onWindow = { p, w -> main.post {
                    val v = WakeVerifier.judge(w, p.wakeWords)
                    if (v is ambient.voice.Verdict.Reject) AmbientState.log("창: " + w.words.joinToString(" ") { "${it.text}(${"%.1f".format(it.conf)})" }.ifBlank { "(빈 결과)" })
                    apply(conductor.verified(v))
                } },
                heard = { t -> if (t.isNotBlank()) main.post { if (conductor.phase != Phase.SLEEPING) AmbientState.log("들은 것: $t") } })
            main.post { ears = e; AmbientState.update { it.copy(model = "듣는 중 (기기 안에서만)") }; if (!listening) e.start() }
        } catch (e: Exception) {
            main.post { AmbientState.update { it.copy(model = "음성 모델 실패: ${e.message}") } }
        }
    }

    private val ticker = object : Runnable { override fun run() { apply(conductor.tick()); main.postDelayed(this, 1000) } }
    private val bridgePoll = object : Runnable {
        override fun run() {
            net.execute { bridge.refresh(); main.post { AmbientState.update { it.copy(bridge = bridge.status()) } } }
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
            is Fx.Log -> AmbientState.log(f.line)
            is Fx.SaveProfile -> profilesStore.save(f.profile)
            is Fx.FetchWeather -> {
                val korean = conductor.current?.voice?.lang?.startsWith("en") != true
                net.execute { val r = Weather.fetch(this, f.dayOffset, korean); main.post { apply(conductor.weather(r)) } }
            }
            is Fx.Ask -> net.execute {
                val r = bridge.ask(f.profile, f.submissionId, f.text, f.conversation) { main.post { apply(conductor.brainReceived(f.submissionId)) } }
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
        if (on) { ears?.stop(); resumeDictation() }
        else { dictation.stop(); ears?.start() }
    }

    private fun resumeDictation() {
        if (listening && !mouth.isSpeaking && conductor.phase != Phase.SLEEPING) dictation.start(conductor.current?.voice?.lang ?: "ko")
        if (conductor.phase == Phase.SLEEPING && !listening) ears?.start()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        ears?.close(); dictation.stop(); mouth.shutdown(); io.shutdownNow(); net.shutdownNow()
        AmbientState.update { AmbientState.Snapshot() }
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Ambient", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, AmbientActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Ambient 대기 중").setContentText("이름을 부르면 깨어나요 · 소리는 기기 안에서만 처리")
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, n)
    }

    companion object {
        private const val CHANNEL = "ambient"
        private const val ID = 4711
    }
}
