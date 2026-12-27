package com.g1ya777.mmeslay

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** An error with a message for the user. */
class UserError(val text: Int, cause: Throwable? = null) : Exception(cause)

/** Decodes any audio (or video sound track) the phone can play into 16 kHz mono 16-bit samples. */
class AudioImport(private val ctx: Context, private val uri: Uri) {
    private var resampler: Resampler? = null
    private var rate = 0
    private var channels = 0
    private var encoding = 0

    fun run(onDuration: (Long) -> Unit, cancelled: () -> Boolean, sink: (ShortArray) -> Unit) {
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(ctx, uri, null)
            } catch (e: Exception) {
                throw UserError(R.string.error_open_file, e)
            }
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw UserError(R.string.error_no_audio)
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            if (format.containsKey(MediaFormat.KEY_DURATION)) onDuration(format.getLong(MediaFormat.KEY_DURATION) / 1000)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            if (mime == "audio/raw") copyRaw(extractor, format, cancelled, sink)
            else decode(extractor, format, mime, cancelled, sink)
            if (!cancelled()) resampler?.let { sink(toPcm16(it.flush())) }
        } finally {
            extractor.release()
        }
    }

    private fun copyRaw(ex: MediaExtractor, format: MediaFormat, cancelled: () -> Boolean, sink: (ShortArray) -> Unit) {
        setFormat(format, sink)
        val size = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        val buf = ByteBuffer.allocateDirect(maxOf(size, 1 shl 18))
        while (!cancelled()) {
            buf.clear()
            val n = ex.readSampleData(buf, 0)
            if (n < 0) return
            buf.position(0)
            buf.limit(n)
            convert(buf, sink)
            ex.advance()
        }
    }

    private fun decode(
        ex: MediaExtractor, format: MediaFormat, mime: String, cancelled: () -> Boolean, sink: (ShortArray) -> Unit,
    ) {
        val codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            throw UserError(R.string.error_format, e)
        }
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (!cancelled()) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    setFormat(codec.outputFormat, sink)
                } else if (o >= 0) {
                    if (info.size > 0) {
                        if (rate == 0) setFormat(codec.outputFormat, sink)
                        val buf = codec.getOutputBuffer(o)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        convert(buf, sink)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        } catch (e: IllegalStateException) { // also MediaCodec.CodecException
            throw UserError(R.string.error_format, e)
        } finally {
            codec.release()
        }
    }

    private fun setFormat(f: MediaFormat, sink: (ShortArray) -> Unit) {
        val newRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        encoding = if (f.containsKey("pcm-encoding")) f.getInteger("pcm-encoding") else PCM_16
        if (newRate != rate) {
            resampler?.let { sink(toPcm16(it.flush())) }
            rate = newRate
            resampler = Resampler(newRate)
        }
    }

    private fun convert(raw: ByteBuffer, sink: (ShortArray) -> Unit) {
        val buf = raw.slice().order(ByteOrder.nativeOrder())
        val mono: FloatArray = when (encoding) {
            PCM_16 -> buf.asShortBuffer().let { b -> mix(b.remaining()) { b.get(it) / 32768f } }
            PCM_FLOAT -> buf.asFloatBuffer().let { b -> mix(b.remaining()) { b.get(it) } }
            PCM_8 -> mix(buf.remaining()) { ((buf.get(it).toInt() and 0xff) - 128) / 128f }
            PCM_24 -> mix(buf.remaining() / 3) {
                val v = (buf.get(3 * it).toInt() and 0xff) or ((buf.get(3 * it + 1).toInt() and 0xff) shl 8) or
                    (buf.get(3 * it + 2).toInt() shl 16)
                v / 8388608f
            }
            PCM_32 -> buf.asIntBuffer().let { b -> mix(b.remaining()) { b.get(it) / 2147483648f } }
            else -> throw UserError(R.string.error_format)
        }
        if (mono.isNotEmpty()) sink(toPcm16(resampler!!.process(mono)))
    }

    private inline fun mix(count: Int, sample: (Int) -> Float): FloatArray {
        val out = FloatArray(count / channels)
        for (i in out.indices) {
            var sum = 0f
            for (c in 0 until channels) sum += sample(i * channels + c)
            out[i] = sum / channels
        }
        return out
    }

    private companion object { // AudioFormat.ENCODING_*
        const val PCM_16 = 2
        const val PCM_8 = 3
        const val PCM_FLOAT = 4
        const val PCM_24 = 21
        const val PCM_32 = 22
    }
}
