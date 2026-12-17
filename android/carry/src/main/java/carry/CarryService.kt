package carry

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.*
import android.util.Log
import android.widget.Toast
import com.inc0.carry.R
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Keeps the models in memory between commands and runs one command at a time. The model
 * loads on its own thread; until it is there, Carry does not listen. A foreground service, because Android
 * reclaims a background process of this size first. It holds a wake lock only while a command runs, and has no timers.
 */
class CarryService : Service() {
    companion object {
        private const val TAG = "Carry"
        @Volatile private var self: CarryService? = null
        val busy get() = self?.working == true
        val loadingModel get() = self?.loading == true
        @Volatile var status = "not started"; private set
        /** The first failed check, or null when Carry is ready to talk. */
        fun asleep(c: Context): Asleep? { val s = self; val models = Model.entries.all { it.ready(c) }
            return Health.asleep(Facts(c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED, c.getSystemService(NotificationManager::class.java).areNotificationsEnabled(), Hands.on != null, models, Fetch.running, Fetch.line,
                s != null && s.brain != 0L, s != null && s.ears != 0L, s == null || s.loading, s?.let { it.loadError ?: it.earsError }, s?.plan() ?: Plan(Mode.IDLE, true, true, true, 5, ""), s?.let { (SystemClock.elapsedRealtime() - it.loadSince) / 1000 } ?: 0)) }
        /** The last thing Carry said about itself, and the same once its time is over. */
        val last: Status get() = self?.told ?: Status(State.READY)
        val now: Status get() = last.let { if (it.over(SystemClock.elapsedRealtime())) Status(State.READY) else it }
        fun talk(c: Context) = c.startForegroundService(Intent(c, CarryService::class.java).setAction("talk"))
        fun wake() { self?.let { s -> s.woken = true; s.lastCommand = SystemClock.elapsedRealtime(); s.loadError = null; replan() } }
        fun retry() { self?.let { it.loadError = null; replan() } }
        fun start(c: Context) = c.startForegroundService(Intent(c, CarryService::class.java))
        /** The button that starts Carry never stops it: people press again to ask "did you hear me?". Stop has its own buttons. */
        fun press(c: Context) { val s = self; if (s == null) { Toast.makeText(c, "Open Carry once to start it", Toast.LENGTH_LONG).show(); return }
            val t = SystemClock.elapsedRealtime(); if (t - s.pressedAt < 350) return; s.pressedAt = t
            if (s.working) Hands.on?.panel?.poke() else s.hear() }
        fun stopCommand() { self?.let { s -> synchronized(s.turn) { if (!s.working) return; if (!s.stop) { s.stop = true; s.tell(State.STOPPING, "Finishing the current operation") } }; s.ui.removeCallbacks(s.cancelling); s.cancelling.run() } }
        fun run(text: String) { self?.command(text, System.nanoTime(), null) }
        fun bench(args: String) { self?.bench(args) }
        fun replan() { self?.let { s -> s.work.execute { s.apply() } } }
    }

    private val work = Executors.newSingleThreadExecutor { Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY); it.run() }, "carry") }
    private val loader = Executors.newSingleThreadExecutor { Thread(it, "carry-model") }
    private val brainLock = ReentrantLock()           // held while the model loads, runs or is freed
    private val reader = Reader()
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var working = false
    @Volatile private var stop = false
    private val turn = Any()                          // a command's start, stop, end and what is said about it change together
    /** The engine forgets a cancel that comes just before a step begins, so it is repeated until the command has ended. */
    private val cancelling = object : Runnable { override fun run() { if (working && stop) { cancelBrain(); ui.postDelayed(this, 200) } } }
    @Volatile private var brain = 0L
    private val gate = Any()                          // Stop comes from another thread than the worker that frees the model
    @Volatile private var ears = 0L
    @Volatile private var loading = true              // until the first look at what to load
    @Volatile private var loadError: String? = null
    @Volatile private var woken = false
    @Volatile private var told = Status(State.READY)
    @Volatile private var pressedAt = -350L
    private var words = ""                            // what the owner said in this command
    private var lastDone = ""                         // the last action that went through in this command
    private var earsError: String? = null
    @Volatile private var loadSince = SystemClock.elapsedRealtime()
    private var engine = false                        // ggml's libraries are registered once per process
    private var loaded = Triple(false, 0, 0)          // gpu, threads, image tokens the model was loaded with
    private var lastLoad = JSONObject()
    @Volatile private var lastCommand = -Policy.ACTIVE_MS
    private lateinit var prefs: SharedPreferences
    private lateinit var lock: PowerManager.WakeLock
    private var apps: List<App> = emptyList()
    private val power get() = getSystemService(PowerManager::class.java)

    override fun onBind(i: Intent?) = null
    override fun onCreate() {
        super.onCreate(); prefs = getSharedPreferences("carry", MODE_PRIVATE); Diary.open(this)
        val before = prefs.getString("stage", "").orEmpty(); Diary.add("START ${packageManager.getPackageInfo(packageName, 0).versionName}" + if (before.isEmpty()) "" else ", last run ended during: $before")
        // Loading ended the app last time. Trying again by itself would do it again, for ever; the owner presses Retry.
        if (before == "model") { val e = Diary.exits(this, 1).firstOrNull()
            if (e == null || e.reason !in setOf(ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED, 16 /* updated */)) loadError = "The app was ended while loading: " + (e?.let { Diary.why(it) } ?: "unknown reason") }
        prefs.edit().remove("stage").commit()
        lock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "carry:command").apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel("carry", "Carry", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(changes, IntentFilter().apply { addAction(Intent.ACTION_BATTERY_LOW); addAction(Intent.ACTION_BATTERY_OKAY); addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) })
        power.addThermalStatusListener(mainExecutor) { work.execute { apply() } }
        // A GPU driver crash takes the whole process down. If the last GPU try never finished, do not try again.
        if (prefs.getBoolean("gpuTrying", false)) prefs.edit().putBoolean("gpuTrying", false).putString("backend", "cpu").putString("gpuNote", "crashed the app").commit()
        self = this
    }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE.takeIf { Build.VERSION.SDK_INT >= 34 } ?: 0
        // After a restart by the system the app is not visible, and Android then refuses the microphone type.
        runCatching { startForeground(1, note("Starting"), types or if (mic && i != null) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0) }
            .onFailure { startForeground(1, note("Starting"), types) }
        val talk = i?.action == "talk"
        work.execute {
            if (!talk || apps.isEmpty()) scanApps()
            apply()
        }
        if (talk) press(this) else Update.check(this)
        return START_STICKY
    }
    override fun onDestroy() { self = null; stop = true; cancelBrain(); unregisterReceiver(changes); loader.execute { brainLock.withLock { dropBrain() } }; work.execute { dropEars(); reader.close() }; work.shutdown(); loader.shutdown(); super.onDestroy() }
    private val changes = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { work.execute { apply() } } }
    override fun onTrimMemory(level: Int) { if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) work.execute { apply() } }

    // ---- what stays loaded
    private fun conditions(): Conditions {
        val b = getSystemService(BatteryManager::class.java); val m = ActivityManager.MemoryInfo().also { getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return Conditions(b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), b.isCharging, power.isPowerSaveMode, power.currentThermalStatus, m.lowMemory, working,
            SystemClock.elapsedRealtime() - lastCommand, if (prefs.getBoolean("saver", false)) Choice.SAVER else Choice.AUTO, woken)
    }
    private fun plan() = Policy.plan(conditions(), prefs.getInt("threads", 5))
    private fun apply() {
        if (!engine) { engine = true; stage("engine") { Diary.add("ENGINE " + Native.backends(applicationInfo.nativeLibraryDir.toByteArray()).decodeToString()) } }
        if (woken && SystemClock.elapsedRealtime() - lastCommand >= Policy.ACTIVE_MS) woken = false
        val p = plan()
        if (!p.keepSpeech) dropEars() else if (ears == 0L) loadEars()
        show(p); runCatching { loader.execute { applyBrain() } }
    }
    private fun applyBrain() = brainLock.withLock { try {
        val p = plan()
        if (!p.keepModel) dropBrain()
        else if (brain == 0L && loadError == null && Model.BRAIN.ready(this) && Model.EYES.ready(this) && p.mayThink && (p.mode != Mode.SAVER || woken)) {
            loadBrain(p)
            if (woken) { lastCommand = SystemClock.elapsedRealtime(); ui.removeCallbacks(idle); ui.postDelayed(idle, Policy.ACTIVE_MS + 500) } // the minute starts when it is awake
        } else return@withLock
        show(plan())
    } finally { loading = false } }
    private fun loadEars() { if (Model.EARS.ready(this)) { ears = Native.sttLoad(Model.EARS.at(this).path.toByteArray()); Diary.add("SPEECH loaded: ${ears != 0L}"); if (ears != 0L) warmEars(ears); earsError = if (ears == 0L) "speech model" else null } }
    private fun dropEars() { val h = ears; ears = 0; if (h != 0L) reader.queue { Native.sttFree(h) }.get() }
    /** Reads a second of silence. Android moves unused memory away, and the first reading after that took 3.5 s instead of 1.2 on the Flip7. */
    private fun warmEars(h: Long) { val n = plan().threads; warmedAt = SystemClock.elapsedRealtime(); reader.queue { Native.stt(h, FloatArray(Ears.RATE), "en".toByteArray(), n) } }
    private var warmedAt = 0L
    private fun dropBrain() = synchronized(gate) { val h = brain; brain = 0; if (h != 0L) Native.free(h) }
    private fun cancelBrain() = synchronized(gate) { if (engine) Native.cancel(brain) }
    private fun loadBrain(p: Plan, gpu: Boolean = prefs.getString("backend", "cpu") == "gpu", imageTokens: Int = prefs.getInt("imageTokens", 512)): String? { loading = true; loadSince = SystemClock.elapsedRealtime(); try {
        dropBrain(); val t0 = SystemClock.elapsedRealtimeNanos(); val r = arrayOfNulls<ByteArray>(2)
        if (gpu) prefs.edit().putBoolean("gpuTrying", true).commit()
        val sys = assets.open("sico-system.txt").readBytes()
        Diary.add("MODEL loading, gpu $gpu, ${p.threads} threads")
        val h = stage("model") { Native.load(Model.BRAIN.at(this).path.toByteArray(), Model.EYES.at(this).path.toByteArray(), sys, File(noBackupFilesDir, "prompt-${Model.BRAIN.sha.take(12)}-${if (gpu) "gpu" else "cpu"}-1.2.0").path.toByteArray(), gpu, p.threads, imageTokens, r) }
        if (gpu) prefs.edit().putBoolean("gpuTrying", false).commit()
        val said = r[0]?.decodeToString().orEmpty()
        if (h == 0L) { Log.w(TAG, "load failed: $said"); Diary.add("MODEL failed: $said"); if (said != "cancelled") loadError = said.ifEmpty { "no reason given" }; return said.ifEmpty { "no reason given" } }
        loadError = null
        brain = h; loaded = Triple(gpu, p.threads, imageTokens)
        lastLoad = JSONObject(said).put("wall_ms", ms(t0)).put("gpu", gpu).put("threads", p.threads).put("devices", r[1]?.decodeToString()); Log.i(TAG, "LOAD $lastLoad"); Diary.add("MODEL $lastLoad"); return null } finally { loading = false }
    }

    /** Remembers on disk what is running, because a native crash or a kill leaves no other trace for the next start. */
    private fun <T> stage(name: String, f: () -> T): T { prefs.edit().putString("stage", name).commit(); try { return f() } finally { prefs.edit().remove("stage").commit() } }

    // ---- one command
    private fun hear() {
        words = ""
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { tell(State.NOT_READY, "Microphone access needed"); return }
        // Asleep means not listening, however the press arrived. Say why instead.
        asleep(this)?.let { a -> if (a.fix == Fix.WAKE) wake(); if (a.fix == Fix.WAKE) tell(State.WAKING, "Talk when the eyes open") else tell(a.state(), a.reason); return }
        buzz()                                        // answer the press at once, whatever happens next
        begin {
            if (ears == 0L) loadEars()
            if (ears == 0L) { tell(State.FAILED, "The speech model is not downloaded yet. Open Carry."); return@begin }
            val h0 = ears; val threads = plan().threads
            if (SystemClock.elapsedRealtime() - maxOf(warmedAt, lastCommand) > 30_000) warmEars(h0)      // while the owner starts to talk
            val s = reader.Session(object : Whisper {
                override fun lang(pcm: FloatArray) = Native.sttLang(h0, pcm, threads).decodeToString()
                override fun text(pcm: FloatArray, lang: String) = Native.stt(h0, pcm, lang.toByteArray(), threads).decodeToString()
            }, prefs.getString("speech", null) ?: "auto") { Reflex.whole(it, apps) }
            val h = Ears.listen({ stop }, s, { tell(State.LISTENING) }) ?: run { if (!stop) tell(State.FAILED, "I heard nothing"); return@begin }
            buzz(25); tell(State.READING, "Reading your words")
            val text = s.text(h.pcm, h.speechEndNs); val sttMs = (System.nanoTime() - h.speechEndNs) / 1_000_000
            Diary.add("HEARD “$text” $sttMs ms after the last word")
            if (stop) return@begin
            words = text; if (text.isNotEmpty()) tell(State.UNDERSTOOD)
            val m = JSONObject().put("heard_ms", sttMs).put("audio_ms", h.pcm.size / 16)
            if (text.isEmpty()) tell(State.FAILED, "I did not catch that") else execute(text, h.speechEndNs, m)
        }
    }
    private fun command(text: String, t0: Long, m: JSONObject?) = begin { words = text; execute(text, t0, m ?: JSONObject()) }
    private fun begin(body: () -> Unit) {
        synchronized(turn) { if (working) return; working = true; stop = false; words = ""; lastDone = ""; tell(State.STARTING) }
        work.execute {
            lock.acquire(5 * 60_000L)
            try { body() } catch (t: Throwable) { Log.e(TAG, "command failed", t); tell(State.FAILED, "Something went wrong: ${t.message}") }
            finally { synchronized(turn) { if (stop) tell(State.STOPPED, if (lastDone.isEmpty()) "Nothing was done" else "Already done: $lastDone"); lastCommand = SystemClock.elapsedRealtime(); working = false }
                getSystemService(NotificationManager::class.java).notify(1, note(status))      // its button says Talk again
                lock.release(); apply(); ui.removeCallbacks(idle); ui.postDelayed(idle, Policy.ACTIVE_MS + 500) }
        }
    }
    private val idle = Runnable { if (!working) { work.execute { apply() }; Update.check(this) } }

    private fun execute(text: String, t0: Long, m: JSONObject) {
        val act = Reflex.parse(text, apps)
        if (act == null || carry.body.Words.place(text) != null) carry.body.Presence.on?.hear(text)?.let { tell(State.DONE, it); return }          // about Carry itself, and not a command: changes it at once, no model
        val hands = Hands.on ?: run { tell(State.FAILED, "Turn on Carry in Settings › Accessibility"); return }
        m.put("cmd_chars", text.length)
        Diary.add("COMMAND ${act?.javaClass?.simpleName ?: "for the model"}, ${apps.size} apps known")
        var why: String? = null
        if (act != null) {
            if (stop) return
            if (act !is Act.Stop) tell(State.ACTING, when (act) { is Act.Open -> "Opening ${act.app.label}"; is Act.NoApp -> "Looking for “${act.name}”"; is Act.Global -> "Going to ${act.what}"; is Act.Scroll -> "Scrolling ${act.dir}"; is Act.Type -> "Typing"; is Act.Tap -> "Tapping “${act.label}”"; Act.Stop -> "" })
            var did = when (act) { is Act.Global -> "Went to ${act.what}"; is Act.Scroll -> "Scrolled ${act.dir}"; is Act.Type -> "Typed"; is Act.Tap -> "Tapped “${act.label}”"; is Act.NoApp -> "Tapped “${act.name}”"; else -> "" }
            var sure = true
            why = when (act) {
                is Act.Stop -> null
                is Act.Open -> hands.open(act.app) ?: run { tell(State.CHECKING, "Is ${act.app.label} open?"); sure = hands.reaches(act.app.pkg); did = if (sure) "${act.app.label} is open" else "I asked the phone to open ${act.app.label}"; null }
                is Act.NoApp -> hands.tapNamed(act.name).let { if (it == NOT_FOUND || it == AMBIGUOUS) "No app called “${act.name}”" else it }
                is Act.Global -> hands.global(act.what)
                is Act.Scroll -> Guard.app(hands.pkg) ?: hands.scroll(act.dir)
                is Act.Type -> hands.type(act.text)
                is Act.Tap -> hands.tapNamed(act.label)
            }
            if (why != NOT_FOUND && why != AMBIGUOUS) { record(m.put("path", "direct").put("kind", act.javaClass.simpleName).put("ok", why == null).put("command_ms", (System.nanoTime() - t0) / 1e6)); if (act is Act.Stop) tell(State.STOPPED, "Nothing was running") else { if (why == null) lastDone = did; if (!stop) tell(if (sure) verdict(why) else State.UNSURE, why ?: did) }; return }
        }
        think(text, t0, hands, m)
    }
    private fun think(task: String, t0: Long, hands: Hands, m: JSONObject) {
        val p = plan()
        if (!p.mayThink) { tell(State.FAILED, "Not now: ${p.why}"); return }
        if (!Model.BRAIN.ready(this) || !Model.EYES.ready(this)) { tell(State.FAILED, "This needs the model, which is not downloaded yet. Open Carry."); return }
        var waiting = false
        while (!brainLock.tryLock(200, TimeUnit.MILLISECONDS)) {
            if (stop) return
            if (!waiting) { waiting = true; tell(State.WAITING, "Starting the model") }
        }
        try { thinkLocked(task, t0, hands, m, p) } finally { brainLock.unlock() }
    }
    private fun thinkLocked(task: String, t0: Long, hands: Hands, m: JSONObject, p: Plan) {
        val cold = brain == 0L
        if (cold) { tell(State.WAITING, "Starting the model"); loadBrain(p)?.let { if (!stop) tell(State.FAILED, "The model did not load: $it"); return } }
        m.put("path", "model").put("cold", cold)
        if (hands.pkg == packageName) { hands.global("home"); hands.settle() }   // Carry's own face is never the screen to work on
        val history = ArrayList<String>(); val steps = org.json.JSONArray(); var end = "I could not finish that in 12 steps"; var fin = State.FAILED
        for (i in 1..12) {
            if (stop) { end = "stopped"; break }
            if (plan().mayThink.not()) { end = plan().why; break }
            val closed = Guard.app(hands.pkg); if (closed != null) { end = closed; fin = State.BLOCKED; break }
            tell(State.THINKING, "Step $i"); val ts = SystemClock.elapsedRealtimeNanos(); val shot = hands.shot(loaded.third * 32 * 32)
            if (shot == null) { end = "this app does not allow its screen to be read"; break }
            val shotMs = ms(ts); if (stop) { end = "stopped"; break }
            val user = "Task:\n$task\n\nHistory:\n" + history.mapIndexed { k, s -> "${k + 1}. $s" }.joinToString("\n")
            val r = arrayOfNulls<ByteArray>(3)
            val ok = Native.step(brain, user.trim().toByteArray(), shot.rgb, shot.w, shot.h, PREFILL, 220, true, r)
            steps.put(JSONObject(r[1]?.decodeToString() ?: "{}").put("screenshot_ms", shotMs))
            if (!ok) { end = if (stop) "stopped" else r[2]?.decodeToString() ?: "the model failed"; break }
            val a = Action.parse(r[0]!!.decodeToString()); if (a == null) { end = "the model's reply made no sense"; break }
            if (stop) { end = "stopped"; break }
            if (a.kind == "answer") { end = a.text; fin = State.DONE; break }
            if (a.kind == "status") { end = if (a.text == "complete") "I could not check the result. Please look." else "I could not do that"; if (a.text == "complete") fin = State.UNSURE; break }
            tell(State.ACTING, a.summary.ifEmpty { a.kind })
            val label = if (a.x >= 0) hands.labelAt(a.x, a.y) else ""
            val no = when (a.kind) {
                "click", "double_tap", "long_press" -> Guard.tap(label, hands.pkg) ?: (if (label.isEmpty()) Guard.tap(a.summary, hands.pkg) else null)
                    ?: hands.touch(a.x, a.y, if (a.kind == "long_press") 900 else 50, if (a.kind == "double_tap") 2 else 1)
                "drag" -> Guard.tap(label, hands.pkg) ?: hands.drag(a.x, a.y, a.x2, a.y2)
                "scroll" -> hands.scroll(a.text)
                "input_text" -> hands.type(a.text, replace = true)
                "keyboard_enter" -> hands.enter()
                "navigate_home" -> hands.global("home"); "navigate_back" -> hands.global("back")
                else -> { Thread.sleep(1000); null }
            }
            if (no != null) { end = "Stopped: $no"; fin = verdict(no); break }
            history += a.summary.ifEmpty { a.kind }; lastDone = history.last(); hands.settle()
        }
        record(m.put("steps", steps).put("command_ms", (System.nanoTime() - t0) / 1e6)); if (!stop) tell(fin, end)
    }

    // ---- measuring
    /** "text" is never logged: only times, counts and which path ran. */
    private fun record(m: JSONObject) {
        val mi = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }; val c = conditions()
        m.put("pss_mb", mi.totalPss / 1024).put("swap_pss_mb", (mi.getMemoryStat("summary.total-swap")?.toIntOrNull() ?: 0) / 1024).put("battery", c.batteryPct).put("thermal", c.thermal).put("at", System.currentTimeMillis())
        Log.i(TAG, "RESULT $m"); Diary.add("RESULT $m"); runCatching { File(getExternalFilesDir(null), "results.jsonl").appendText("$m\n") }
    }
    /** Times one step on the current screen, GPU then CPU, and keeps the faster. Takes no action. Each gets [STEP_LIMIT_MS]; Stop ends it. */
    private fun bench(args: String) = begin { brainLock.withLock { measure(args) } }
    private fun measure(args: String) {
        val hands = Hands.on ?: run { tell(State.FAILED, "Turn on Carry in Accessibility first"); return }
        val task = "Task:\nDescribe nothing; open the first item on this screen.\n\nHistory:"; val took = HashMap<Boolean, Double>(); val img = 256
        for (gpu in if (args == "gpu") listOf(true) else listOf(true, false)) {
            if (stop) break
            val name = if (gpu) "GPU" else "CPU"
            tell(State.MEASURING, "$name: loading the model")
            val err = loadBrain(plan(), gpu, img); if (stop) break
            if (err != null) { loadError = null; record(JSONObject().put("path", "bench").put("gpu", gpu).put("error", err)); continue }
            val shot = hands.shot(img * 32 * 32) ?: run { tell(State.FAILED, "This screen cannot be read. Try from another app."); null } ?: break
            tell(State.MEASURING, "$name: one screen, at most ${STEP_LIMIT_MS / 1000} s")
            if (gpu) prefs.edit().putBoolean("gpuTrying", true).commit()
            val late = Runnable { cancelBrain() }; ui.postDelayed(late, STEP_LIMIT_MS)
            val r = arrayOfNulls<ByteArray>(3); val t0 = SystemClock.elapsedRealtimeNanos()
            val ok = Native.step(brain, task.toByteArray(), shot.rgb, shot.w, shot.h, PREFILL, 120, true, r); ui.removeCallbacks(late)
            if (gpu) prefs.edit().putBoolean("gpuTrying", false).commit()
            val kind = r[0]?.decodeToString()?.let { Action.parse(it) }?.kind
            if (ok && kind != null) took[gpu] = ms(t0).toDouble()
            record(JSONObject().put("path", "bench").put("load", lastLoad).put("image_tokens_max", img).put("step", JSONObject(r[1]?.decodeToString() ?: "{}")).put("ok", ok).put("action", kind).put("wall_ms", ms(t0)).put("error", r[2]?.decodeToString()))
        }
        if (!stop && took.isEmpty()) { if (last.state != State.FAILED) tell(State.FAILED, "Neither finished one screen in ${STEP_LIMIT_MS / 1000} s") }
        else if (!stop) {
            val gpu = took.minBy { it.value }.key
            prefs.edit().putString("backend", if (gpu) "gpu" else "cpu").putInt("imageTokens", img).putInt("threads", 5).apply()
            tell(State.DONE, "Using the ${if (gpu) "GPU" else "CPU"}: ${(took[gpu]!! / 1000).toInt()} s for one screen")
        }
        dropBrain()                                     // loaded again the normal way afterwards
    }
    private val STEP_LIMIT_MS = 90_000L
    private val PREFILL = "<think>\n\n</think>\n\n".toByteArray()
    private fun ms(t0: Long) = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000

    // ---- telling the owner
    private fun scanApps() { apps = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName, it.activityInfo.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0) }.distinct() }
    /** The character over other apps shows the same state as the panel. */
    private fun showBody() { val w = when (now.state) { State.ASLEEP, State.WAKING, State.NOT_READY -> carry.body.Work.ASLEEP; State.STARTING, State.LISTENING -> carry.body.Work.LISTENING; State.READING -> carry.body.Work.READING
        State.WAITING, State.THINKING, State.MEASURING -> carry.body.Work.THINKING; State.UNDERSTOOD, State.ACTING, State.CHECKING, State.STOPPING -> carry.body.Work.ACTING; State.DONE -> carry.body.Work.DONE; State.BLOCKED -> carry.body.Work.REFUSED
        State.FAILED, State.UNSURE -> carry.body.Work.FAILED; State.READY, State.STOPPED -> if (asleep(this) != null) carry.body.Work.ASLEEP else carry.body.Work.NONE }; carry.body.Presence.on?.work(w) }
    private fun buzz(vararg ms: Long) { runCatching { val v = getSystemService(Vibrator::class.java)
        val e = when (ms.size) { 0 -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK); 1 -> VibrationEffect.createOneShot(ms[0], VibrationEffect.DEFAULT_AMPLITUDE); else -> VibrationEffect.createWaveform(longArrayOf(0) + ms, -1) }
        if (Build.VERSION.SDK_INT >= 33) v.vibrate(e, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH)) else v.vibrate(e) } }
    private fun verdict(why: String?) = if (why == null) State.DONE else if (Guard.isRefusal(why)) State.BLOCKED else State.FAILED
    /** The one place that says what Carry is doing. The face, the panel over other apps and the notification all read it from here. */
    private fun tell(state: State, detail: String = ""): Unit = synchronized(turn) {
        if (stop && working && state != State.STOPPING && state != State.STOPPED) return@synchronized          // Stop was pressed: nothing may look like it goes on
        val s = Status(state, detail, words, SystemClock.elapsedRealtime()); told = s; status = "${state.word}${if (detail.isEmpty()) "" else ": $detail"}"
        Diary.add("SAID $status"); showBody(); if (state.finished) ui.postDelayed({ showBody() }, state.staysMs + 50)
        when (state) { State.DONE, State.UNSURE -> buzz(35, 65, 35); State.FAILED -> buzz(180); State.BLOCKED -> buzz(100, 80, 100); else -> {} }
        val panel = Hands.on?.panel
        if (panel != null) panel.poke() else if (state.finished && Update.screen == null) ui.post { Toast.makeText(this, status, Toast.LENGTH_LONG).show() }   // no accessibility, no panel
        getSystemService(NotificationManager::class.java).notify(1, note(status))
    }
    private fun show(p: Plan) { val mode = when (p.mode) { Mode.ACTIVE -> "Active"; Mode.IDLE -> "Idle"; Mode.SAVER -> "Battery Saver" }; showBody(); if (working || now.state != State.READY) return; status = "$mode: ${p.why}. Model ${if (brain != 0L) "loaded" else "not loaded"}, speech ${if (ears != 0L) "loaded" else "not loaded"}."
        Log.i(TAG, "MODE $status"); Diary.add("MODE $status"); getSystemService(NotificationManager::class.java).notify(1, note(status)) }
    private fun note(s: String) = Notification.Builder(this, "carry").setSmallIcon(R.drawable.ic_carry).setContentText(s).setOngoing(true).setOnlyAlertOnce(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, FaceActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(Notification.Action.Builder(null, if (working) "Stop" else "Talk", PendingIntent.getBroadcast(this, 1, Intent(this, Tap::class.java), PendingIntent.FLAG_IMMUTABLE)).build()).build()
}

/** The notification's Talk / Stop button. */
class Tap : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if (CarryService.busy) CarryService.stopCommand() else CarryService.press(c) } }

/** Test entry for a connected computer. The manifest limits it to callers holding DUMP, which adb's shell has and apps cannot get. */
class Shell : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { when (i.action) {
        "com.inc0.carry.RUN" -> CarryService.run(i.getStringExtra("text") ?: return)
        "com.inc0.carry.BENCH" -> CarryService.bench(i.getStringExtra("args").orEmpty())
        "com.inc0.carry.STOP" -> CarryService.stopCommand()
        "com.inc0.carry.BODY" -> { i.getStringExtra("go")?.split(",")?.let { carry.body.Presence.on?.go(it[0].toFloat(), it[1].toFloat()) }; i.getStringExtra("say")?.let { Log.i("CarryBody", "answer ${carry.body.Presence.on?.hear(it)}") }; Log.i("CarryBody", carry.body.Presence.on?.dump() ?: "no body") }
        "com.inc0.carry.SAVER" -> { c.getSharedPreferences("carry", Context.MODE_PRIVATE).edit().putBoolean("saver", i.getBooleanExtra("on", false)).commit(); CarryService.replan() }
    } }
}
