package ambient.voice.android

import ambient.voice.Earcon
import ambient.voice.EarconSynth
import ambient.voice.Voice
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.annotation.RequiresApi
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Speech out: per-assistant TTS voice, synthesised earcons, and the soft "thinking" pulse. Main thread. */
@RequiresApi(26)
class Mouth(ctx: Context, private val log: (String) -> Unit, private val onDone: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var ready = false
    private val queue = ArrayList<Pair<String, Voice>>()
    private val speaking = AtomicInteger(0)
    private val tts: TextToSpeech = TextToSpeech(ctx.applicationContext) { status ->
        main.post {
            ready = status == TextToSpeech.SUCCESS
            if (!ready) log("⚠ 음성 출력(TTS) 초기화 실패 ($status) — 설정 > 텍스트 음성 변환 확인")
            queue.forEach { (t, v) -> say(t, v) }; queue.clear()
        }
    }
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

    init {
        tts.setAudioAttributes(attrs)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { if (speaking.decrementAndGet() <= 0) { speaking.set(0); main.post(onDone) } }
            @Deprecated("old API") override fun onError(id: String?) { onDone(id) }
        })
    }

    val isSpeaking get() = speaking.get() > 0 || thinking

    fun say(text: String, v: Voice) {
        if (!ready) { queue += text to v; return }
        val loc = if (v.lang.startsWith("en")) Locale.US else Locale.KOREA
        val lr = tts.setLanguage(loc)
        if (lr < 0) log("⚠ TTS에 ${loc.displayLanguage} 음성이 없어요 ($lr) — Google 음성 데이터 설치 필요")
        val voices = tts.voices?.filter { it.locale.language == loc.language && !it.isNetworkConnectionRequired }?.sortedBy { it.name }.orEmpty()
        if (v.voiceIndex >= 0 && voices.isNotEmpty()) tts.voice = voices[v.voiceIndex % voices.size]
        tts.setPitch(v.pitch); tts.setSpeechRate(v.rate)
        speaking.incrementAndGet()
        tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), "u" + System.nanoTime())
    }

    fun play(e: Earcon) {
        val pcm = EarconSynth.pcm(e)
        val track = AudioTrack.Builder().setAudioAttributes(attrs)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(EarconSynth.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
        track.write(pcm, 0, pcm.size); track.play()
        main.postDelayed({ track.release() }, pcm.size * 1000L / EarconSynth.RATE + 200)
    }

    @Volatile private var thinking = false
    private val pulse = object : Runnable { override fun run() { if (thinking) { play(Earcon.THINK); main.postDelayed(this, 900) } } }
    fun thinkLoop(on: Boolean) { if (on == thinking) return; thinking = on; if (on) main.post(pulse) else main.removeCallbacks(pulse) }

    fun shutdown() { thinking = false; main.removeCallbacksAndMessages(null); tts.shutdown() }
}

/**
 * Dictation after a verified wake, through the phone's own recogniser (offline preferred). Restarts
 * itself after every result until stopped, and pauses while the assistant is talking (no self-echo).
 */
class Dictation(private val ctx: Context, private val log: (String) -> Unit, private val onFinal: (String) -> Unit, private val onPartial: (String) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var sr: SpeechRecognizer? = null
    private var wanted = false
    private var lang = "ko"
    private var preferOffline = true
    private var forceDefault = false

    fun available() = SpeechRecognizer.isRecognitionAvailable(ctx)

    private var lastErr = -1
    fun start(language: String) {
        if (!available()) { log("⚠ 이 폰에 음성 인식 서비스가 없어요 (Google 앱/음성 인식 확인)"); return }
        lang = language; wanted = true; main.post { begin() }
    }
    fun stop() { wanted = false; main.post { sr?.cancel(); sr?.destroy(); sr = null } }

    private fun begin() {
        if (!wanted) return
        if (sr == null) sr = (if (!forceDefault && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else SpeechRecognizer.createSpeechRecognizer(ctx)).apply { setRecognitionListener(listener) }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (lang.startsWith("en")) "en-US" else "ko-KR")
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        sr?.startListening(i)
    }

    private fun again(delay: Long = 150) { if (wanted) main.postDelayed({ begin() }, delay) }

    private val listener = object : RecognitionListener {
        override fun onResults(b: Bundle?) {
            b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let(onFinal)
            again()
        }
        override fun onPartialResults(b: Bundle?) { b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial) }
        override fun onError(error: Int) {
            // 6 = speech timeout, 7 = no match: normal silence. Anything else is worth seeing once.
            if (error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT && error != SpeechRecognizer.ERROR_NO_MATCH && error != lastErr) log("받아쓰기 오류 $error")
            lastErr = error
            if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) { wanted = false; return }
            // 12/13: the offline language pack isn't there — use whatever recogniser the phone has instead
            if ((error == 12 || error == 13) && preferOffline) { preferOffline = false; sr?.destroy(); sr = null; forceDefault = true }
            again(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 600 else 250)
        }
        override fun onReadyForSpeech(p: Bundle?) { lastErr = -1 }
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(v: Float) {}
        override fun onBufferReceived(b: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(t: Int, p: Bundle?) {}
    }
}
