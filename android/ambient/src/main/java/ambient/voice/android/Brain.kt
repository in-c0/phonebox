package ambient.voice.android

import ambient.Conversation
import ambient.Reconciled
import ambient.voice.Availability
import ambient.voice.HandoffPrompt
import ambient.voice.Brain
import ambient.voice.Eta
import ambient.voice.Profile
import ambient.voice.Voice
import ambient.voice.WeatherReport
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.location.LocationManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.roundToInt

/** Outcome of one submission as the bridge reports it. */
sealed class BrainResult {
    data class Accepted(val text: String, val conversationId: String?) : BrainResult()
    data class Rejected(val reason: String) : BrainResult()
    /** Network broke after the request may have been delivered: never resend, reconcile instead. */
    data class Uncertain(val reason: String) : BrainResult()
}

/**
 * Talks to ambient-bridge on the owner's Mac: finds it with Bonjour (`_ambient._tcp`), pairs once
 * (token kept in app-private prefs), asks, long-polls for the answer, and reconciles by id.
 */
class BridgeClient(ctx: Context, private val prefs: SharedPreferences, private val log: (String) -> Unit) {
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    @Volatile var base: String? = prefs.getString("bridge.base", null); private set
    @Volatile private var health: JSONObject? = null
    @Volatile var lastError: String? = null; private set

    fun status(): String = when {
        base == null || health == null -> "맥 연결 전 · 시간·날씨·설정은 지금도 돼요"
        prefs.getString("bridge.token", null) == null -> "맥에서 설치 명령을 다시 실행하면 연결돼요"
        else -> "맥 연결됨"
    }

    fun availability(b: Brain): Availability {
        val h = health ?: return if (b == Brain.OPEN_MODEL) Availability.NOT_WIRED else Availability.OFFLINE
        if (prefs.getString("bridge.token", null) == null) return Availability.OFFLINE
        val engines = h.optJSONObject("engines") ?: JSONObject()
        return when (b) {
            Brain.CLAUDE_MAC -> if (engines.optBoolean("claude")) Availability.UP else Availability.NOT_WIRED
            Brain.GPT_MAC -> if (engines.optBoolean("gpt")) Availability.UP else Availability.NOT_WIRED
            Brain.OPEN_MODEL -> Availability.NOT_WIRED
        }
    }

    fun setManual(url: String) { base = url.trimEnd('/'); prefs.edit().putString("bridge.base", base).apply() }

    private var discovering = false
    fun discover() {
        if (discovering) return
        discovering = true
        nsd.discoverServices("_ambient._tcp.", NsdManager.PROTOCOL_DNS_SD, object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) {
                @Suppress("DEPRECATION")
                nsd.resolveService(s, object : NsdManager.ResolveListener {
                    override fun onServiceResolved(r: NsdServiceInfo) {
                        @Suppress("DEPRECATION") val host = r.host?.hostAddress ?: return
                        val url = if (host.contains(':')) "http://[$host]:${r.port}" else "http://$host:${r.port}"
                        if (url != base) { log("Mac 발견: $url"); setManual(url) }
                    }
                    override fun onResolveFailed(s: NsdServiceInfo, e: Int) {}
                })
            }
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) { discovering = false }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { discovering = false }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        })
    }

    /** Blocking. Refreshes health and pairs if the bridge has its pairing window open. */
    fun refresh() {
        val b = base ?: return
        health = try { http("GET", "$b/v1/health", null, auth = false).second } catch (e: IOException) { lastError = e.message; null }
        val h = health ?: return
        if (prefs.getString("bridge.token", null) == null && h.optBoolean("pairing")) {
            try {
                val (code, body) = http("POST", "$b/v1/pair", JSONObject().put("device", Build.MODEL), auth = false)
                if (code == 200 && body.has("token")) { prefs.edit().putString("bridge.token", body.getString("token")).apply(); log("Mac과 페어링됨") }
            } catch (e: IOException) { lastError = e.message }
        }
    }

    /** Blocking. [onReceived] fires once the bridge has logged the id. */
    fun ask(p: Profile, id: String, text: String, conv: Conversation, handoff: String = "", onReceived: () -> Unit): BrainResult {
        val b = base ?: return BrainResult.Rejected("no bridge")
        val combined = HandoffPrompt.compose(text, handoff)
        val body = JSONObject().put("id", id).put("assistant", p.display).put("persona", p.persona).put("text", combined)
            .put("engine", if (p.brain == Brain.GPT_MAC) "gpt" else "claude")
            .put("conversation", when (conv) { is Conversation.Resume -> JSONObject().put("type", "resume").put("id", conv.id); else -> JSONObject().put("type", "new") })
        val first = try { http("POST", "$b/v1/ask", body) } catch (e: IOException) { return BrainResult.Uncertain("send: ${e.message}") }
        when {
            first.first == 401 || first.first == 400 -> return BrainResult.Rejected("bridge ${first.first}") // refused before running
            first.first !in 200..299 -> return BrainResult.Uncertain("bridge ${first.first}")
        }
        return follow(b, id, first.second, onReceived)
    }

    private fun follow(b: String, id: String, start: JSONObject, onReceived: () -> Unit): BrainResult {
        var s = start
        var told = false
        val deadline = System.currentTimeMillis() + 5 * 60_000
        while (true) {
            when (s.optString("state")) {
                "accepted" -> return BrainResult.Accepted(s.optString("text"), s.optString("conversationId").ifBlank { null })
                "rejected" -> return BrainResult.Rejected(s.optString("error", "rejected"))
                "received" -> if (!told) { told = true; onReceived() }
                "not_found" -> return BrainResult.Uncertain("bridge lost the id")
            }
            if (System.currentTimeMillis() > deadline) return BrainResult.Uncertain("no answer in 5 min")
            s = try { http("GET", "$b/v1/submissions/$id?wait=25", null).second } catch (e: IOException) { return BrainResult.Uncertain("poll: ${e.message}") }
        }
    }

    /** Verified lookup: the bridge's own log is the record. Network failure = UNKNOWN. */
    fun reconcile(id: String): Triple<Reconciled, BrainResult?, String?> {
        val b = base ?: return Triple(Reconciled.UNKNOWN, null, null)
        val (code, s) = try { http("GET", "$b/v1/submissions/$id", null) } catch (e: IOException) { return Triple(Reconciled.UNKNOWN, null, null) }
        return when {
            code == 404 && s.optString("state") == "not_found" -> Triple(Reconciled.NOT_FOUND, null, null)
            s.optString("state") == "accepted" -> Triple(Reconciled.ACCEPTED, BrainResult.Accepted(s.optString("text"), null), s.optString("conversationId").ifBlank { null })
            s.optString("state") == "rejected" -> Triple(Reconciled.UNKNOWN, BrainResult.Rejected(s.optString("error")), null)
            else -> Triple(Reconciled.UNKNOWN, null, null)
        }
    }

    private fun http(method: String, url: String, body: JSONObject?, auth: Boolean = true): Pair<Int, JSONObject> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method; c.connectTimeout = 4_000; c.readTimeout = 40_000
        if (auth) prefs.getString("bridge.token", null)?.let { c.setRequestProperty("Authorization", "Bearer $it") }
        if (body != null) {
            c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        return code to (runCatching { JSONObject(text) }.getOrNull() ?: JSONObject())
    }
}

/** Local weather without keys: Open-Meteo, coarse last-known location, Sydney if none. */
object Weather {
    @SuppressLint("MissingPermission")
    fun fetch(ctx: Context, dayOffset: Int, korean: Boolean): WeatherReport? = try {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val loc = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: lm.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER) }.getOrNull()
        val (lat, lon, place) = if (loc != null) Triple(loc.latitude, loc.longitude, if (korean) "여기" else "here") else Triple(-33.87, 151.21, if (korean) "시드니" else "Sydney")
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=auto&forecast_days=2"
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5_000; c.readTimeout = 8_000
        val d = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONObject("daily")
        WeatherReport(dayOffset, place, d.getJSONArray("temperature_2m_min").getDouble(dayOffset).roundToInt(),
            d.getJSONArray("temperature_2m_max").getDouble(dayOffset).roundToInt(),
            d.getJSONArray("precipitation_probability_max").optInt(dayOffset, 0))
    } catch (e: Exception) { null }
}

/** Voices and ETA history survive restarts; plain prefs (no secrets, no drafts — drafts live in the sealed SessionBook). */
class ProfileStore(private val prefs: SharedPreferences) {
    fun load(defaults: List<Profile>): List<Profile> = defaults.map { p ->
        val j = prefs.getString("voice.${p.id}", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@map p
        p.copy(voice = Voice(j.optDouble("pitch", p.voice.pitch.toDouble()).toFloat(), j.optDouble("rate", p.voice.rate.toDouble()).toFloat(),
            j.optString("lang", p.voice.lang), j.optInt("voiceIndex", p.voice.voiceIndex)))
    }
    fun save(p: Profile) = prefs.edit().putString("voice.${p.id}", JSONObject().put("pitch", p.voice.pitch.toDouble())
        .put("rate", p.voice.rate.toDouble()).put("lang", p.voice.lang).put("voiceIndex", p.voice.voiceIndex).toString()).apply()

    fun loadEta(): Eta {
        val j = prefs.getString("eta", null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return Eta()
        return Eta(j.keys().asSequence().associateWith { k -> j.getJSONArray(k).let { a -> (0 until a.length()).map { a.getLong(it) } } })
    }
    fun saveEta(e: Eta) = prefs.edit().putString("eta", JSONObject(e.snapshot().mapValues { JSONArray(it.value) }).toString()).apply()
}
