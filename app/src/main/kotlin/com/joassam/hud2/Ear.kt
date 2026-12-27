package com.joassam.hud2

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 받아 적은 한 마디. took: 기록에 남길 걸린 시간 */
class Said(val text: String, val during: Sound, val partial: Boolean, val took: String)

/**
 * 마이크를 한 번 열고 계속 듣는 귀. 껐다 켜지 않으므로 "띠링" 소리가 나지 않음.
 * 소리는 폰 안에서만 처리하고 저장하지 않음.
 */
class Ear(ctx: Context, private val heard: (Said) -> Unit, private val state: (String) -> Unit) {
    private val c = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var run = false
    /** 앱이나 카카오가 말하는 중인지. 끝 알림이 안 와도 정한 때가 지나면 풀림 */
    @Volatile private var appUntil = 0L
    @Volatile private var guideUntil = 0L
    @Volatile private var cutter: Cutter? = null
    private val left = AtomicInteger()

    fun appVoice(on: Boolean) { appUntil = if (on) System.currentTimeMillis() + 25_000 else 0 }
    fun guideVoice(on: Boolean) { guideUntil = if (on) System.currentTimeMillis() + 12_000 else 0 }
    private fun sound() = System.currentTimeMillis().let { if (it < appUntil) Sound.APP else if (it < guideUntil) Sound.GUIDE else Sound.NONE }

    /** 사람이 말하는 중 */
    val talking get() = cutter?.talking == true && sound() == Sound.NONE
    /** 말하는 중이거나 받아 적는 중. 이때는 "못 들었어요"라고 하지 않음 */
    val busy get() = talking || left.get() > 0
    /** 끼어든 말을 중간에 끊지 않고 끝까지 들음 */
    fun keepListening() { cutter?.keep = true }

    fun start() {
        if (run) return
        run = true
        Thread({ listen() }, "ear").start()
    }

    fun stop() { run = false }

    private fun say(s: String) = main.post { if (run) state(s) } // 끈 뒤에 늦게 온 알림으로 화면을 되살리지 않음

    private fun listen() {
        val q = LinkedBlockingQueue<Piece>(8)
        // 시동을 바로 다시 걸어도 앞의 귀가 완전히 닫힌 뒤에만 엶. 마이크를 여는 귀는 언제나 하나
        while (!ONE.tryAcquire(200, TimeUnit.MILLISECONDS)) if (!run) return
        try { hear(q) } finally { ONE.release() }
    }

    private fun hear(q: LinkedBlockingQueue<Piece>) {
        val vad: Vad
        val rec: OfflineRecognizer
        try {
            say("음성 준비 중")
            rec = engine(EarModel.dir(c))
            vad = Vad(c.assets, VadModelConfig().apply { sileroVadModelConfig = SileroVadModelConfig("silero_vad.onnx", 0.35f, 0.6f, 0.12f, 512, 10f); sampleRate = RATE; numThreads = 1 })
        } catch (t: Throwable) {
            Log2.add("음성 엔진 오류: ${t.javaClass.simpleName} ${t.message.orEmpty()}"); main.post { if (run) state("음성 엔진 오류"); run = false }; return
        }
        val worker = Thread({
            while (run || q.isNotEmpty()) {
                val x = q.poll(300, TimeUnit.MILLISECONDS) ?: continue
                val s = rec.createStream()
                try {
                    val t0 = System.currentTimeMillis(); s.acceptWaveform(x.samples, RATE); rec.decode(s)
                    val t = rec.getResult(s).text.trim()
                    val took = "말 %.1f초, 받아 적기 %.1f초".format(x.samples.size / RATE.toFloat(), (System.currentTimeMillis() - t0) / 1000f)
                    if (t.isNotEmpty() && run) main.post { if (run) heard(Said(t, x.during, x.partial, took)) }
                } catch (e: Throwable) { Log2.add("말 알아듣기 오류: ${e.message.orEmpty()}") } finally { s.release(); left.decrementAndGet() }
            }
        }, "ear-words").apply { start() }
        var wait = 1000L
        while (run) { // 마이크가 끊기면 스스로 다시 엶
            val why = mic(vad, q)
            cutter = null
            if (!run) break
            Log2.add("마이크 끊김: $why → ${wait / 1000}초 뒤 다시 엶"); say("마이크 다시 여는 중")
            Thread.sleep(wait); wait = minOf(wait * 2, 30_000L)
        }
        worker.join(3000)
        vad.release()
    }

    @SuppressLint("MissingPermission")
    private fun mic(vad: Vad, q: LinkedBlockingQueue<Piece>): String {
        var ar: AudioRecord? = null
        var echo: AcousticEchoCanceler? = null
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(l: MutableList<AudioRecordingConfiguration>) {
                val me = l.firstOrNull { it.clientAudioSessionId == ar?.audioSessionId } ?: return
                say(if (me.isClientSilenced) "다른 앱이 마이크를 쓰는 중" else "듣는 중")
            }
        }
        try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            ar = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, RATE * 4))
            if (ar.state != AudioRecord.STATE_INITIALIZED) return "마이크를 열지 못함"
            ar.registerAudioRecordingCallback(c.mainExecutor, cb)
            ar.startRecording()
            // 앱이 말할 때만 켬. 평소에는 꺼 두어 목소리가 깎이지 않게 함
            echo = runCatching { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(ar.audioSessionId) else null }.getOrNull()
            Log2.add("앱 소리 지우기: " + if (echo != null) "이 폰에서 됨" else "이 폰에 없음")
            runCatching { echo?.enabled = false }
            vad.reset(); vad.clear()
            val cut = Cutter(Silero(vad), RATE) { p ->
                if (p.partial && left.get() > 0) return@Cutter // 미리 듣기는 한가할 때만
                left.incrementAndGet()
                if (!q.offer(p)) { left.decrementAndGet(); Log2.add("알아듣기가 밀려서 한 마디를 건너뜀") }
            }
            cutter = cut; say("듣는 중")
            val b = ShortArray(512)
            var echoOff = 0L
            while (run) {
                val n = ar.read(b, 0, b.size)
                if (n <= 0) return "읽기 오류 $n"
                val now = sound(); val t = System.currentTimeMillis()
                if (now != Sound.NONE) { if (echoOff == 0L) runCatching { echo?.enabled = true }; echoOff = t + 10_000 }
                else if (echoOff in 1 until t && !cut.talking) { runCatching { echo?.enabled = false }; echoOff = 0 }
                cut.feed(FloatArray(n) { b[it] / 32768f }, now)
            }
            return ""
        } catch (e: Exception) {
            return "${e.javaClass.simpleName} ${e.message.orEmpty()}"
        } finally {
            runCatching { echo?.release() }
            ar?.let { a ->
                runCatching { a.unregisterAudioRecordingCallback(cb) }
                runCatching { a.stop() }
                a.release()
            }
        }
    }

    companion object {
        const val RATE = 16000
        private val ONE = Semaphore(1)
        private var rec: OfflineRecognizer? = null // 만드는 데 몇 초 걸려 한 번만 만듦

        @Synchronized private fun engine(d: File): OfflineRecognizer = rec ?: OfflineRecognizer(null, OfflineRecognizerConfig().apply {
            modelConfig = OfflineModelConfig().apply {
                senseVoice = OfflineSenseVoiceModelConfig().apply { model = File(d, "model.int8.onnx").path; language = "ko"; useInverseTextNormalization = false }
                tokens = File(d, "tokens.txt").path
                numThreads = 2
            }
        }).also { rec = it }
    }
}

private class Silero(private val v: Vad) : SpeechFinder {
    override fun accept(x: FloatArray) = v.acceptWaveform(x)
    override fun next(): Pair<Long, Int>? = if (v.empty()) null else v.front().let { v.pop(); it.start to it.samples.size }
    override val talking get() = v.isSpeechDetected()
    override fun flush() = v.flush()
    override fun reset() { v.reset() }
}
