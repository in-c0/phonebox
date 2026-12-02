package ambient

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Debug-only lab: drives SessionBook by hand (no microphone, no transport) so the delivery
 * lifecycle, crash recovery and the encrypted store can be checked on a real phone.
 * Buttons stand in for: verified wake word, dictation, the explicit send command, the agent's
 * receipt/acceptance reports, and a process crash.
 */
class AmbientLabActivity : Activity() {
    private val assistants = listOf("GPT", "Claude", "Jarvis", "Meta")
    private var target = "GPT"
    private lateinit var book: SessionBook
    private var store: SessionStore? = null
    private var encrypted = false

    private lateinit var chips: LinearLayout
    private lateinit var pipeline: LinearLayout
    private lateinit var status: TextView
    private lateinit var draftView: TextView
    private lateinit var input: EditText
    private lateinit var trusted: CheckBox
    private lateinit var echo: CheckBox
    private lateinit var storeInfo: TextView
    private lateinit var log: TextView
    private val lines = ArrayDeque<String>()

    private val bg = Color.rgb(12, 14, 20)
    private val card = Color.rgb(24, 28, 38)
    private val accent = Color.rgb(90, 200, 250)
    private val ok = Color.rgb(80, 220, 140)
    private val warn = Color.rgb(255, 184, 77)
    private val bad = Color.rgb(255, 99, 99)
    private val dim = Color.rgb(140, 148, 165)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openBook("start")
        setContentView(buildUi())
        render()
    }

    private fun openBook(reason: String) {
        try {
            store = if (AndroidSessionStore.isSupported()) AndroidSessionStore.create(this) else null
            encrypted = store != null
            book = SessionBook(store)
            note("$reason: book opened (${if (encrypted) "encrypted store" else "memory only, API ${Build.VERSION.SDK_INT} < 23"})")
            book.unresolved().forEach { note("recovered ${it.recipient} ${it.state} ${it.id.take(8)}") }
        } catch (e: Exception) {
            book = SessionBook(null); encrypted = false
            note("STORE FAILED CLOSED: ${e.javaClass.simpleName} ${e.message}. Running in memory.")
        }
    }

    // ---------- UI ----------
    private fun buildUi(): View {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(16)) }
        root.addView(text("Ambient Lab", 24f, Color.WHITE, bold = true))
        root.addView(text("SessionBook on this phone · no mic, no sending", 13f, dim))

        chips = row(); root.addView(HorizontalScrollView(this).apply { addView(chips); isHorizontalScrollBarEnabled = false }, lp(top = 14))
        pipeline = row(); root.addView(pipeline, lp(top = 12))
        status = text("", 14f, Color.WHITE); root.addView(status, lp(top = 8))

        val draftCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; background = box(card); setPadding(dp(12), dp(10), dp(12), dp(12)) }
        draftCard.addView(text("DRAFT", 11f, dim, bold = true))
        draftView = text("", 16f, Color.WHITE); draftCard.addView(draftView, lp(top = 4))
        root.addView(draftCard, lp(top = 12))

        input = EditText(this).apply {
            hint = "말하는 척 입력 (dictation)"; setHintTextColor(dim); setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            background = box(card); setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        root.addView(input, lp(top = 12))

        root.addView(section("1 · Voice"))
        root.addView(buttons(
            "Wake" to { act("wake") { book.wake(target, true) } },
            "Wake (resume)" to { act("wake resume") { book.wake(target, true, resume = true) } },
            "Unverified wake" to { act("unverified wake") { book.wake(target, false) } },
        ))
        root.addView(buttons(
            "Dictate" to { val t = input.text.toString(); act("dictate") { book.append(target, t) }.also { if (it) input.setText("") } },
            "Edit = field" to { act("edit") { book.edit(target, input.text.toString()) } },
            "Cancel" to { act("cancel") { book.cancel(target) } },
        ))
        trusted = check("owner voice", true); echo = check("echo / AI / TV audio", false)
        root.addView(row().apply { addView(trusted); addView(echo) }, lp(top = 4))
        root.addView(buttons("메시지 전송 (Trigger Send)" to {
            val s = book.authorize(target, explicit = true, trustedSpeaker = trusted.isChecked, echo = echo.isChecked)
            note(if (s != null) "authorized ${s.id.take(8)} → ${s.conversation.label()}" else "send refused (gate)")
        }))

        root.addView(section("2 · Transport (simulated agent)"))
        root.addView(buttons(
            "Dispatch" to { idAct("dispatch") { book.beginDispatch(target, it) != null } },
            "Agent received" to { idAct("received") { book.received(target, it) } },
        ))
        root.addView(buttons(
            "Provider accepted" to { idAct("accepted") { book.accepted(target, it, "conv-${it.take(6)}") } },
            "Rejected" to { idAct("rejected") { book.rejected(target, it) } },
        ))

        root.addView(section("3 · Crash & recovery"))
        root.addView(buttons(
            "Simulate crash" to { openBook("crash"); render() },
            "Lookup: not found" to { idAct("reconcile NOT_FOUND") { book.reconcile(target, it, Reconciled.NOT_FOUND) } },
        ))
        root.addView(buttons(
            "Lookup: unknown" to { idAct("reconcile UNKNOWN") { book.reconcile(target, it, Reconciled.UNKNOWN) } },
            "Abandon (owner)" to { idAct("abandon") { book.abandonUncertain(target, it, ownerConfirmed = true) } },
        ))
        root.addView(buttons("Corrupt file → reopen" to { corrupt() }))

        storeInfo = text("", 12f, dim).apply { typeface = Typeface.MONOSPACE }
        root.addView(section("Store")); root.addView(storeInfo)
        log = text("", 12f, dim).apply { typeface = Typeface.MONOSPACE }
        root.addView(section("Log")); root.addView(log)

        return ScrollView(this).apply { setBackgroundColor(bg); addView(root) }
    }

    private fun render() {
        chips.removeAllViews()
        for (a in assistants) {
            val p = book.pending(a)
            val selected = a == target
            val live = book.active() == a
            val label = buildString { append(a); if (live) append(" ●"); if (p != null) append(" · ${p.state.name.lowercase()}") }
            chips.addView(Button(this).apply {
                text = label; isAllCaps = false; textSize = 13f
                setTextColor(if (selected) bg else Color.WHITE)
                background = box(if (selected) accent else card, stroke = if (live) ok else null)
                setOnClickListener { target = a; render() }
            }, lp(right = 8))
        }

        pipeline.removeAllViews()
        val p = book.pending(target)
        val steps = listOf(Delivery.AUTHORIZED, Delivery.IN_FLIGHT, Delivery.RECEIVED, Delivery.ACCEPTED)
        val reached = p?.let { steps.indexOf(it.state) } ?: -1
        steps.forEachIndexed { i, d ->
            val color = when {
                i > reached -> card
                p != null && i == reached && d != Delivery.AUTHORIZED -> warn
                else -> ok
            }
            pipeline.addView(text(d.name.replace('_', ' '), 10f, if (i > reached) dim else bg, bold = true).apply {
                gravity = Gravity.CENTER; background = box(color); setPadding(dp(4), dp(6), dp(4), dp(6))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(4) })
        }

        val uncertain = p != null && (p.state == Delivery.IN_FLIGHT || p.state == Delivery.RECEIVED)
        status.text = when {
            p == null -> "${target}: ${if (book.active() == target) "listening" else "asleep"} · ${book.conversation(target)?.label() ?: "new"}"
            uncertain -> "⚠ ${target}: 결과 불확실 — 자동 재전송 안 함. lookup 또는 abandon만."
            else -> "${target}: ${p.state.name.lowercase()} · ${p.id.take(8)} · ${p.conversation.label()}"
        }
        status.setTextColor(if (uncertain) warn else Color.WHITE)
        draftView.text = (p?.text ?: book.draft(target)).let { if (it.isNullOrEmpty()) "—" else it }

        val f = File(noBackupFilesDir, "ambient-sessions.bin")
        storeInfo.text = if (!encrypted) "not persisted on this device" else if (!f.exists()) "no file yet" else {
            val head = f.readBytes().take(24).joinToString(" ") { "%02x".format(it) }
            "${f.length()} B · AES-GCM · AndroidKeyStore\n$head …\nplaintext visible: ${containsDraft(f)}"
        }
        log.text = lines.joinToString("\n")
    }

    private fun containsDraft(f: File): String {
        val raw = String(f.readBytes(), Charsets.ISO_8859_1) + String(f.readBytes(), Charsets.UTF_8)
        val hits = assistants.mapNotNull { book.draft(it)?.takeIf { d -> d.length >= 3 } }.any { raw.contains(it) }
        return if (hits) "YES ✗" else "no ✓"
    }

    // ---------- actions ----------
    private fun act(name: String, f: () -> Boolean): Boolean {
        val r = try { f() } catch (e: Exception) { note("$name THREW ${e.javaClass.simpleName}: ${e.message}"); render(); return false }
        note("$target $name → ${if (r) "ok" else "refused"}"); render(); return r
    }

    private fun idAct(name: String, f: (String) -> Boolean) {
        val id = book.pending(target)?.id
        if (id == null) { note("$target $name → nothing pending"); render(); return }
        act(name) { f(id) }
    }

    private fun corrupt() {
        val file = File(noBackupFilesDir, "ambient-sessions.bin")
        if (!file.exists()) { note("no file to corrupt"); render(); return }
        val b = file.readBytes(); b[b.size - 1] = (b[b.size - 1].toInt() xor 1).toByte(); file.writeBytes(b)
        openBook("corrupted")
        note("delete the file? long-press this button")
        render()
    }

    private fun note(s: String) {
        lines.addFirst("${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} $s")
        while (lines.size > 40) lines.removeLast()
    }

    private fun Conversation.label() = when (this) { Conversation.New -> "new chat"; is Conversation.Resume -> "resume $id" }

    // ---------- view helpers ----------
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun lp(top: Int = 0, right: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top); rightMargin = dp(right) }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun box(color: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(10).toFloat(); stroke?.let { setStroke(dp(2), it) }
    }
    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun section(s: String) = text(s.uppercase(), 11f, accent, bold = true).apply {
        layoutParams = lp(top = 18); setPadding(0, 0, 0, dp(6))
    }
    private fun check(label: String, on: Boolean) = CheckBox(this).apply { text = label; isChecked = on; setTextColor(Color.WHITE) }
    private fun buttons(vararg items: Pair<String, () -> Unit>) = row().apply {
        for ((label, f) in items) addView(Button(context).apply {
            text = label; isAllCaps = false; textSize = 13f; setTextColor(Color.WHITE)
            background = box(card); setOnClickListener { f() }
            if (label.startsWith("Corrupt")) setOnLongClickListener {
                File(noBackupFilesDir, "ambient-sessions.bin").delete(); openBook("file deleted"); render(); true
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { rightMargin = dp(6); topMargin = dp(6) })
    }
}
