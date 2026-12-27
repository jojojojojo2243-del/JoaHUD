package com.joassam.hud2

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** 지금 스피커에서 나는 소리. 그동안 잡힌 말은 앱 자신의 목소리일 수 있음 */
enum class Sound { NONE, APP, GUIDE }

/** 말소리 구간 찾기 (실제로는 Silero VAD). start는 마지막 reset 뒤부터 센 자리 */
interface SpeechFinder {
    fun accept(x: FloatArray)
    /** 끝난 말의 (시작 자리, 길이). 없으면 null */
    fun next(): Pair<Long, Int>?
    val talking: Boolean
    fun flush()
    fun reset()
}

/** 한 마디. partial: 앱이 말하는 도중에 미리 들어 보는 조각 (끼어들기 확인용) */
class Piece(val samples: FloatArray, val during: Sound, val partial: Boolean)

/**
 * 계속 들어오는 소리에서 말 한 마디씩을 잘라 냄.
 * - 작은 목소리는 키워서 구간을 찾음
 * - 찾은 자리보다 0.4초 앞부터 잘라 "하이", "집" 같은 첫 글자가 떨어지지 않게 함
 * - 앱이 말을 시작하고 끝낼 때 끊어서, 앱 목소리와 사람 말이 한 마디로 붙지 않게 함
 */
class Cutter(private val vad: SpeechFinder, private val rate: Int, private val out: (Piece) -> Unit) {
    private val ring = FloatArray(rate * 15)
    private var pos = 0L
    private var base = 0L // 마지막 reset 자리
    private var floor = 0L // 이 앞은 이미 쓴 소리
    private var peak = QUIET
    private var during = Sound.NONE
    private var looked = 0L
    /** 사람이 끼어들어 앱이 말을 멈춘 경우: 이어지는 말을 중간에 끊지 않음 */
    @Volatile var keep = false
    val talking get() = vad.talking

    fun feed(x: FloatArray, sound: Sound) {
        if (sound != during) {
            if (!(keep && sound == Sound.NONE && vad.talking)) { cut(); during = sound; keep = false }
        }
        for (v in x) { ring[(pos % ring.size).toInt()] = v; pos++ }
        vad.accept(louder(x))
        if (drain()) { keep = false }
        if (during == Sound.APP && !keep && vad.talking && pos - max(looked, floor) >= rate * 7 / 10) {
            looked = pos
            out(Piece(level(copy(max(floor, pos - rate * 6), pos)), during, true))
        }
    }

    /** 지금까지의 말을 마무리하고 새로 시작 */
    fun cut() { vad.flush(); drain(); vad.reset(); base = pos; floor = pos; peak = min(peak, 0.02f) }

    private fun drain(): Boolean {
        var any = false
        while (true) {
            val (s, n) = vad.next() ?: return any
            val b = base + s
            out(Piece(level(copy(max(b - rate * 4 / 10, floor), min(b + n + rate / 10, pos))), during, false))
            floor = min(b + n, pos); any = true
        }
    }

    private fun copy(from: Long, to: Long): FloatArray {
        val a = max(from, max(0, pos - ring.size)); val n = (to - a).toInt().coerceAtLeast(0)
        return FloatArray(n) { ring[((a + it) % ring.size).toInt()] }
    }

    /** 최근 큰 소리에 맞춰 최대 30배까지 키움 */
    private fun louder(x: FloatArray): FloatArray {
        var e = 0f; for (v in x) e += v * v
        peak = max(max(sqrt(e / max(1, x.size)), peak * 0.985f), 1e-5f)
        val g = min(max(0.08f / peak, 1f), 30f)
        return FloatArray(x.size) { (x[it] * g).coerceIn(-1f, 1f) }
    }

    private fun level(x: FloatArray): FloatArray {
        if (x.isEmpty()) return x
        val s = FloatArray(x.size) { abs(x[it]) }.also { it.sort() }
        val g = min(0.5f / (s[(x.size * 0.98).toInt()] + 1e-6f), 60f)
        for (i in x.indices) x[i] *= g
        return x
    }

    private companion object { const val QUIET = 0.003f }
}
