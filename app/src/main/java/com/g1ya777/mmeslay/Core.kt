package com.g1ya777.mmeslay

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Everything in this file is plain Kotlin with no Android classes, so it can be unit tested.

const val SAMPLE_RATE = 16000

/** Streaming windowed-sinc resampler, any rate to 16 kHz mono. */
class Resampler(inRate: Int, outRate: Int = SAMPLE_RATE) {
    private val passThrough = inRate == outRate
    private val up: Int
    private val down: Int
    private val half: Int
    private val cutoff: Double
    private val taps: Array<FloatArray?>
    private var buf: FloatArray
    private var len: Int
    private var center: Int
    private var phase = 0

    init {
        require(inRate > 0) { "Bad sample rate $inRate" }
        val g = gcd(inRate, outRate)
        up = outRate / g
        down = inRate / g
        cutoff = min(1.0, outRate.toDouble() / inRate) * 0.95
        half = ceil(16 / cutoff).toInt()
        taps = arrayOfNulls(up)
        buf = FloatArray(half * 4 + 8192)
        len = half - 1 // zeros before the first sample
        center = half - 1
    }

    fun process(input: FloatArray, n: Int = input.size): FloatArray {
        if (passThrough) return input.copyOf(n)
        if (len + n > buf.size) buf = buf.copyOf(max(buf.size * 2, len + n))
        System.arraycopy(input, 0, buf, len, n)
        len += n
        var out = FloatArray((n.toLong() * up / down + 2).toInt())
        var count = 0
        while (center + half < len) {
            val h = kernel(phase)
            var sum = 0f
            val start = center - half + 1
            for (k in h.indices) sum += buf[start + k] * h[k]
            if (count == out.size) out = out.copyOf(out.size * 2)
            out[count++] = sum
            phase += down
            center += phase / up
            phase %= up
        }
        val drop = min(center - half + 1, len)
        if (drop > 0) {
            System.arraycopy(buf, drop, buf, 0, len - drop)
            len -= drop
            center -= drop
        }
        return out.copyOf(count)
    }

    /** Pushes out the last samples still waiting for their right-hand context. */
    fun flush(): FloatArray = if (passThrough) FloatArray(0) else process(FloatArray(half))

    private fun kernel(p: Int): FloatArray = taps[p] ?: run {
        val frac = p.toDouble() / up
        val h = DoubleArray(2 * half) { k ->
            val x = (k - half + 1) - frac
            val a = PI * cutoff * x
            val sinc = if (a == 0.0) 1.0 else sin(a) / a
            sinc * (0.5 + 0.5 * cos(PI * (x / half).coerceIn(-1.0, 1.0)))
        }
        val sum = h.sum()
        FloatArray(h.size) { (h[it] / sum).toFloat() }.also { taps[p] = it }
    }

    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
}

/** 16 kHz mono 16-bit WAV that can be appended to and read while it is being written. */
class WavWriter(file: File, append: Boolean) {
    private val out = RandomAccessFile(file, "rw")
    private var bytes = ByteArray(8192)

    @Volatile
    var samples: Long = 0
        private set

    init {
        if (append && out.length() >= HEADER) samples = (out.length() - HEADER) / 2 else out.setLength(0)
        header()
        out.seek(HEADER + samples * 2)
    }

    @Synchronized
    fun write(pcm: ShortArray, n: Int) {
        if (n <= 0) return
        if (bytes.size < n * 2) bytes = ByteArray(n * 2)
        for (i in 0 until n) {
            bytes[2 * i] = pcm[i].toByte()
            bytes[2 * i + 1] = (pcm[i].toInt() shr 8).toByte()
        }
        out.write(bytes, 0, n * 2)
        samples += n
    }

    /** Makes the file playable as it is now, in case the app is killed. */
    @Synchronized
    fun sync() {
        header()
        out.seek(HEADER + samples * 2)
    }

    @Synchronized
    fun close() {
        header()
        out.close()
    }

    private fun header() {
        val data = samples * 2
        val b = java.nio.ByteBuffer.allocate(HEADER.toInt()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt((36 + data).toInt()).put("WAVEfmt ".toByteArray())
        b.putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
        b.putShort(2).putShort(16).put("data".toByteArray()).putInt(data.toInt())
        out.seek(0)
        out.write(b.array())
    }

    companion object {
        const val HEADER = 44L
    }
}

class WavReader(file: File, var position: Long) {
    private val input = RandomAccessFile(file, "r").apply { seek(WavWriter.HEADER + position * 2) }
    private var bytes = ByteArray(0)

    fun read(into: FloatArray, n: Int) {
        if (bytes.size < n * 2) bytes = ByteArray(n * 2)
        input.readFully(bytes, 0, n * 2)
        for (i in 0 until n) {
            val v = (bytes[2 * i].toInt() and 0xff) or (bytes[2 * i + 1].toInt() shl 8)
            into[i] = v / 32768f
        }
        position += n
    }

    fun close() = input.close()
}

/** Finished text plus the words still being worked on. */
class Transcript(base: String) {
    private val done = StringBuilder(base.trim())
    private var forceSpace = done.isNotEmpty()

    var partial = ""
        private set
    private var glue = false

    val committed: String get() = done.toString()

    /** @param startsWord false when the engine split a word at a pause and this is the rest of it. */
    fun update(text: String, startsWord: Boolean): Boolean {
        val clean = text.trim().replace(SPACES, " ")
        if (clean == partial) return false
        partial = clean
        glue = !startsWord && !forceSpace
        return true
    }

    fun commit() {
        if (partial.isEmpty()) return
        done.append(separator()).append(partial)
        partial = ""
        forceSpace = false
    }

    fun separator() = if (done.isEmpty() || partial.isEmpty() || glue) "" else " "

    fun full() = committed + separator() + partial

    private companion object {
        val SPACES = Regex("\\s+")
    }
}

interface LiveDecoder {
    fun accept(samples: FloatArray)
    fun finish()

    /** Decodes everything that is ready; stops early when [stop] says so. */
    fun decode(stop: () -> Boolean)
    fun text(): String
    fun startsWord(): Boolean
    fun isEndpoint(): Boolean
    fun reset()
}

/**
 * Follows a WAV file while it is written and transcribes it. A phone that is slower than the
 * speaker only falls behind and catches up later; no audio is lost.
 */
fun transcribe(
    reader: WavReader,
    decoder: LiveDecoder,
    transcript: Transcript,
    written: () -> Long,
    ended: () -> Boolean,
    cancelled: () -> Boolean,
    onStep: () -> Unit,
) {
    fun step() {
        decoder.decode(cancelled)
        transcript.update(decoder.text(), decoder.startsWord())
        if (decoder.isEndpoint()) {
            transcript.commit()
            decoder.reset()
        }
        onStep()
    }

    while (!cancelled()) {
        val end = ended() // must be read before the length
        val available = written() - reader.position
        if (available >= CHUNK || (end && available > 0)) {
            val n = min(available, CHUNK.toLong()).toInt()
            val chunk = FloatArray(n)
            reader.read(chunk, n)
            decoder.accept(chunk)
            step()
        } else if (end) {
            break
        } else {
            Thread.sleep(30)
        }
    }
    if (!cancelled()) {
        // The model looks ahead, so it needs 2 s of silence to give up the last words.
        repeat(2 * SAMPLE_RATE / CHUNK) {
            decoder.accept(FloatArray(CHUNK))
            step()
        }
        decoder.finish()
        step()
    }
    transcript.commit()
    onStep()
}

private const val CHUNK = SAMPLE_RATE / 10

/** Loudness of a block for the wave: 0 for silence, 1 for loud speech. */
fun loudness(pcm: ShortArray, n: Int): Float {
    if (n <= 0) return 0f
    var sum = 0.0
    for (i in 0 until n) sum += pcm[i].toDouble() * pcm[i]
    val db = 20 * log10(sqrt(sum / n) / 32768 + 1e-9)
    return ((db + 60) / 45).toFloat().coerceIn(0f, 1f)
}

fun toPcm16(x: FloatArray, n: Int = x.size) =
    ShortArray(n) { (x[it] * 32768f).coerceIn(-32768f, 32767f).toInt().toShort() }

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
    else "%d:%02d".format(s / 60, s % 60)
}
