package com.g1ya777.mmeslay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class CoreTest {
    private fun tone(freq: Double, rate: Int, seconds: Int) =
        FloatArray(rate * seconds) { (0.5 * sin(2 * PI * freq * it / rate)).toFloat() }

    private fun resample(x: FloatArray, rate: Int, seed: Long): FloatArray {
        val r = Resampler(rate)
        val random = Random(seed)
        val out = ArrayList<Float>()
        var i = 0
        while (i < x.size) {
            val n = minOf(1 + random.nextInt(5000), x.size - i)
            r.process(x.copyOfRange(i, i + n)).forEach { out += it }
            i += n
        }
        r.flush().forEach { out += it }
        return out.toFloatArray()
    }

    @Test
    fun resamplerKeepsSpeechFrequenciesInPlace() {
        for (rate in intArrayOf(8000, 11025, 16000, 22050, 32000, 44100, 48000, 96000)) {
            val out = resample(tone(1000.0, rate, 2), rate, 1)
            assertTrue("$rate: ${out.size}", abs(out.size - 32000) <= 2)
            val want = tone(1000.0, SAMPLE_RATE, 2)
            for (i in 200 until 31800) assertEquals("$rate at $i", want[i], out[i], 0.005f)
        }
    }

    @Test
    fun resamplerRemovesWhatWouldAlias() {
        val out = resample(tone(12000.0, 48000, 1), 48000, 2)
        val rms = sqrt(out.drop(200).dropLast(200).map { it * it }.average())
        assertTrue("rms $rms", rms < 0.001)
    }

    @Test
    fun resamplerDoesNotDependOnBlockSizes() {
        val x = tone(440.0, 44100, 1)
        assertArrayEquals(resample(x, 44100, 3), resample(x, 44100, 4), 1e-6f)
    }

    @Test
    fun wavCanBeContinued() {
        val file = File.createTempFile("test", ".wav")
        WavWriter(file, append = false).apply { write(shortArrayOf(1, -2, 300), 3); close() }
        val w = WavWriter(file, append = true)
        assertEquals(3, w.samples)
        w.write(shortArrayOf(-32768, 32767), 2)
        w.close()
        assertEquals(44L + 10, file.length())
        val back = FloatArray(5)
        WavReader(file, 0).apply { read(back, 5); close() }
        assertArrayEquals(floatArrayOf(1f, -2f, 300f, -32768f, 32767f), FloatArray(5) { back[it] * 32768 }, 0f)
        val header = java.nio.ByteBuffer.wrap(file.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(46, header.getInt(4)) // file size - 8
        assertEquals(16000, header.getInt(24))
        assertEquals(10, header.getInt(40)) // bytes of audio
        file.delete()
    }

    @Test
    fun transcriptJoinsWordsSplitAtAPause() {
        val t = Transcript("")
        t.update(" axxam", startsWord = true)
        t.commit()
        t.update("-nni  yelha", startsWord = false)
        assertEquals("axxam-nni yelha", t.full())
        t.commit()
        t.update("azul", startsWord = true)
        assertEquals("axxam-nni yelha azul", t.full())
        assertFalse(t.update("azul ", startsWord = true))
    }

    @Test
    fun continuedTranscriptStartsANewWord() {
        val t = Transcript("azul fell-awen")
        t.update("d", startsWord = false)
        assertEquals("azul fell-awen d", t.full())
        t.commit()
        t.commit()
        assertEquals("azul fell-awen d", t.full())
    }

    /** Checks that every sample arrives once and in order; "text" is the number of seconds heard. */
    private class Counter : LiveDecoder {
        val heard = ArrayList<Float>()
        var finished = false
        private var segment = 0
        override fun accept(samples: FloatArray) { samples.forEach { heard += it } }
        override fun finish() { finished = true }
        override fun decode(stop: () -> Boolean) = Thread.sleep(1)
        override fun text() = " w".repeat((heard.size - segment) / 16000)
        override fun startsWord() = true
        override fun isEndpoint() = heard.size - segment >= 48000
        override fun reset() { segment = heard.size }
    }

    @Test
    fun slowTranscriptionLosesNothing() {
        val file = File.createTempFile("test", ".wav")
        val writer = WavWriter(file, append = false)
        val total = 16000 * 10 + 777
        val pcm = ShortArray(total) { (it % 30000).toShort() }
        var ended = false
        val t = thread {
            var i = 0
            while (i < total) {
                val n = minOf(800, total - i)
                writer.write(pcm.copyOfRange(i, i + n), n)
                i += n
                Thread.sleep(1)
            }
            writer.close()
            ended = true
        }
        val decoder = Counter()
        val transcript = Transcript("")
        transcribe(WavReader(file, 0), decoder, transcript, { writer.samples }, { ended }, { false }) {}
        t.join()
        assertTrue(decoder.finished)
        assertEquals(total + 32000, decoder.heard.size)
        for (i in 0 until total) assertEquals(pcm[i] / 32768f, decoder.heard[i], 0f)
        assertEquals(12, transcript.full().split(" ").size)
        file.delete()
    }

    @Test
    fun cancelKeepsTheTextSoFar() {
        val file = File.createTempFile("test", ".wav")
        val writer = WavWriter(file, append = false)
        writer.write(ShortArray(160000), 160000)
        writer.close()
        val decoder = Counter()
        val transcript = Transcript("")
        transcribe(WavReader(file, 0), decoder, transcript, { writer.samples }, { true }, { decoder.heard.size >= 40000 }) {}
        assertEquals("w w", transcript.full())
        assertFalse(decoder.finished)
        file.delete()
    }

    @Test
    fun loudnessAndClock() {
        assertEquals(0f, loudness(ShortArray(800), 800), 0f)
        assertEquals(1f, loudness(ShortArray(800) { if (it % 2 == 0) 20000 else -20000 }, 800), 0f)
        assertEquals("0:05", clock(5900))
        assertEquals("1:01:01", clock(3661000))
    }
}
