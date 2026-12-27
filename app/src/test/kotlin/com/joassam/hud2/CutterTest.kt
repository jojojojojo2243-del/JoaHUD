package com.joassam.hud2

import org.junit.Assert.*
import org.junit.Test

/** 말 자르기 시험. 말소리 찾기는 "소리가 크면 말"로 흉내 내고, 말마다 다른 높이의 값을 넣어 어느 부분이 남았는지 봄 */
class CutterTest {
    private class Loud : SpeechFinder {
        private var n = 0L; private var from = -1L; private var quiet = 0; private val q = ArrayDeque<Pair<Long, Int>>()
        override val talking get() = from >= 0
        override fun accept(x: FloatArray) {
            val on = x.maxOf { kotlin.math.abs(it) } > 0.04f
            // 실제처럼 조금 늦게 알아챔: 시작을 0.2초 늦게 잡음
            if (on) { if (from < 0) from = n + 3200; quiet = 0 } else if (from >= 0) { quiet += x.size; if (quiet >= 9600) { q.add(from to maxOf(1, (n - quiet + x.size - from).toInt())); from = -1 } }
            n += x.size
        }
        override fun next() = q.removeFirstOrNull()
        override fun flush() { if (from >= 0) { q.add(from to maxOf(1, (n - from).toInt())); from = -1 } }
        override fun reset() { n = 0; from = -1; quiet = 0; q.clear() }
    }
    private val got = ArrayList<Piece>()
    private val cut = Cutter(Loud(), 16000) { got += it }
    private fun play(sec: Double, level: Float, s: Sound = Sound.NONE) = repeat((sec * 16000 / 512).toInt()) { cut.feed(FloatArray(512) { i -> if (i % 2 == 0) level else -level }, s) }
    private val whole get() = got.filter { !it.partial }

    @Test fun firstSyllableIsKeptAndQuietVoiceIsHeard() {
        play(2.0, 0f); play(1.0, 0.004f); play(1.0, 0f)
        assertEquals(1, whole.size); val x = whole[0].samples
        val voice = x.count { kotlin.math.abs(it) > 0.1f }
        assertTrue("말 1초가 다 들어 있음: $voice", voice >= 15_800); assertTrue("크기를 맞춤", x.max() in 0.2f..0.6f)
    }

    /** "네?"가 끝나자마자 말해도 앱 말과 따로, 처음부터 */
    @Test fun answerRightAfterAppVoice() {
        play(1.0, 0f); play(0.4, 0.2f, Sound.APP); play(1.0, 0.05f); play(1.0, 0f)
        assertEquals(listOf(Sound.APP, Sound.NONE), whole.map { it.during })
        assertTrue(whole[1].samples.count { kotlin.math.abs(it) > 0.1f } >= 15_300)
    }

    @Test fun cutInIsHeardToTheEnd() {
        play(1.0, 0f); play(1.6, 0.2f, Sound.APP); assertTrue("도중에 미리 들어 봄", got.any { it.partial })
        cut.keep = true; play(1.0, 0.05f, Sound.NONE); play(1.0, 0f)
        assertEquals("말을 중간에 끊지 않음", 1, whole.size); assertTrue(whole[0].samples.size > 2.4 * 16000)
        play(1.0, 0.05f); play(1.0, 0f); assertEquals(Sound.NONE, whole.last().during)
    }

    @Test fun longDriveKeepsWorking() {
        repeat(40) { play(1.0, 0.03f, if (it % 5 == 0) Sound.GUIDE else Sound.NONE); play(1.0, 0f) }
        assertEquals(40, whole.size); assertTrue(whole.all { it.samples.size in 15_000..26_000 })
    }
}
