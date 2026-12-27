package com.joassam.hud2

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** SenseVoice 음성 자료(약 239MB)를 처음 한 번만 받음. 지문(SHA-256)이 맞을 때만 씀 */
object EarModel {
    private const val BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/main/"
    private class F(val name: String, val size: Long, val sha: String)
    private val files = listOf(
        F("tokens.txt", 315894, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
        F("model.int8.onnx", 239233841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"))

    @Volatile var status = ""; private set
    @Volatile var busy = false; private set

    fun dir(c: Context) = File(c.filesDir, "sensevoice")
    fun ready(c: Context) = files.all { File(dir(c), it.name).length() == it.size }

    fun fetch(ctx: Context) {
        val c = ctx.applicationContext
        synchronized(this) { if (busy || ready(c)) return; busy = true }
        Thread {
            status = try {
                val d = dir(c).apply { mkdirs() }
                if (d.usableSpace < 500L shl 20) error("폰 저장 공간이 모자랍니다 (500MB 필요)")
                files.forEach { one(d, it) }
                Log2.add("음성 자료 받기 끝"); ""
            } catch (e: Exception) {
                "받기 실패: ${e.message ?: e.javaClass.simpleName}. 다시 누르면 이어서 받습니다".also { Log2.add(it) }
            } finally { busy = false }
        }.start()
    }

    private fun one(d: File, f: F) {
        val out = File(d, f.name); val part = File(d, f.name + ".part")
        if (out.length() == f.size) return
        if (part.length() > f.size) part.delete()
        if (part.length() < f.size) {
            val h = URL(BASE + f.name).openConnection() as HttpURLConnection
            h.connectTimeout = 15000; h.readTimeout = 30000
            if (part.length() > 0) h.setRequestProperty("Range", "bytes=${part.length()}-")
            try {
                val code = h.responseCode
                if (code != 200 && code != 206) error("서버 응답 $code")
                var got = if (code == 206) part.length() else 0L
                h.inputStream.use { i -> FileOutputStream(part, code == 206).use { o ->
                    val b = ByteArray(1 shl 16)
                    while (true) {
                        val n = i.read(b); if (n < 0) break
                        o.write(b, 0, n); got += n
                        status = "받는 중 ${got * 100 / f.size}%"
                    }
                } }
            } finally { h.disconnect() }
        }
        if (part.length() != f.size) error("받다가 끊겼습니다")
        val m = MessageDigest.getInstance("SHA-256")
        part.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; m.update(b, 0, n) } }
        if (m.digest().joinToString("") { "%02x".format(it) } != f.sha) { part.delete(); error("받은 파일이 깨졌습니다") }
        if (!part.renameTo(out)) error("저장하지 못했습니다")
    }
}
