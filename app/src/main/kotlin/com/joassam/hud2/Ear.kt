package com.joassam.hud2

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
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
import java.util.concurrent.TimeUnit

/**
 * 마이크를 한 번 열고 계속 듣는 귀. 껐다 켜지 않으므로 "띠링" 소리가 나지 않음.
 * 소리는 폰 안에서만 처리하고 저장하지 않음.
 */
class Ear(ctx: Context, private val heard: (String) -> Unit, private val state: (String) -> Unit) {
    private val c = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var run = false
    /** 앱이 말하는 동안에는 자기 목소리를 듣지 않음 */
    @Volatile var deafUntil = 0L

    fun start() {
        if (run) return
        run = true
        Thread({ listen() }, "ear").start()
    }

    fun stop() { run = false }

    private fun say(s: String) = main.post { state(s) }

    private fun listen() {
        val q = LinkedBlockingQueue<FloatArray>(8)
        val vad: Vad
        val rec: OfflineRecognizer
        try {
            say("음성 준비 중")
            rec = engine(EarModel.dir(c))
            vad = Vad(c.assets, VadModelConfig().apply { sileroVadModelConfig = SileroVadModelConfig("silero_vad.onnx", 0.4f, 0.6f, 0.25f, 512, 10f); sampleRate = RATE; numThreads = 1 })
        } catch (t: Throwable) {
            run = false; Log2.add("음성 엔진 오류: ${t.javaClass.simpleName} ${t.message}"); say("음성 엔진 오류"); return
        }
        val worker = Thread({
            while (run || q.isNotEmpty()) {
                val x = q.poll(300, TimeUnit.MILLISECONDS) ?: continue
                val s = rec.createStream()
                try {
                    s.acceptWaveform(x, RATE); rec.decode(s)
                    val t = rec.getResult(s).text.trim()
                    if (t.isNotEmpty() && run) main.post { if (run) heard(t) }
                } catch (e: Throwable) { Log2.add("말 알아듣기 오류: ${e.message}") } finally { s.release() }
            }
        }, "ear-words").apply { start() }
        var wait = 1000L
        while (run) { // 마이크가 끊기면 스스로 다시 엶
            val why = mic(vad, q)
            if (!run) break
            Log2.add("마이크 끊김: $why → ${wait / 1000}초 뒤 다시 엶"); say("마이크 다시 여는 중")
            Thread.sleep(wait); wait = minOf(wait * 2, 30_000L)
        }
        worker.join(3000)
        vad.release()
    }

    @SuppressLint("MissingPermission")
    private fun mic(vad: Vad, q: LinkedBlockingQueue<FloatArray>): String {
        var ar: AudioRecord? = null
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
            vad.reset(); say("듣는 중")
            val b = ShortArray(512)
            while (run) {
                val n = ar.read(b, 0, b.size)
                if (n <= 0) return "읽기 오류 $n"
                if (System.currentTimeMillis() < deafUntil) { vad.reset(); continue }
                vad.acceptWaveform(FloatArray(n) { b[it] / 32768f })
                while (!vad.empty()) {
                    val s = vad.front().samples; vad.pop()
                    if (!q.offer(s)) Log2.add("알아듣기가 밀려서 한 마디를 건너뜀")
                }
            }
            return ""
        } catch (e: Exception) {
            return "${e.javaClass.simpleName} ${e.message}"
        } finally {
            ar?.let { a ->
                runCatching { a.unregisterAudioRecordingCallback(cb) }
                runCatching { a.stop() }
                a.release()
            }
        }
    }

    companion object {
        const val RATE = 16000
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
