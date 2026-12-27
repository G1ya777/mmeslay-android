package com.g1ya777.mmeslay

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/**
 * One recording or one imported file. A producer thread writes the WAV file; a second thread
 * transcribes that file as it grows.
 */
class Job(private val app: App, val session: Session, private val uri: Uri?) {
    @Volatile private var stopped = false
    @Volatile private var cancelled = false
    @Volatile private var ended = false
    @Volatile private var error: Int? = null
    private lateinit var writer: WavWriter

    /** Stops the microphone; the remaining audio is still transcribed. */
    fun stop() {
        if (session.phase != Phase.RECORDING) return
        session.phase = Phase.FINISHING
        stopped = true
        app.changed()
    }

    /** Stops everything and keeps the text there is. */
    fun cancel() {
        cancelled = true
        stopped = true
    }

    /** @param onEnd called on a background thread. */
    fun start(onEnd: () -> Unit) {
        val s = session
        val base = s.text
        s.message = null
        s.partial = ""
        s.loading = true
        app.levels.clear()
        thread(name = "transcribe") {
            try {
                val append = s.audio != null
                val file = s.audio ?: File(app.audioDir, "${System.currentTimeMillis()}.wav").also { s.audio = it }
                writer = WavWriter(file, append)
                val from = writer.samples
                s.recorded = from
                s.decoded = from
                thread(name = "audio") { produce() }
                run(file, from, base)
            } catch (e: Throwable) {
                Log.e(TAG, "Transcription failed", e)
                error = error ?: if (e is IOException) R.string.error_storage else R.string.error_engine
                s.loading = false
                // Keep the microphone going: the audio is worth saving even without text.
                while (::writer.isInitialized && !ended) Thread.sleep(50)
            }
            try {
                finish()
            } catch (e: Throwable) {
                Log.e(TAG, "Saving failed", e)
                s.message = R.string.error_storage
                s.phase = if (s.text.isBlank()) Phase.IDLE else Phase.DONE
            }
            s.loading = false
            app.job = null
            app.changed()
            onEnd()
        }
    }

    private fun run(file: File, from: Long, base: String) {
        val s = session
        val transcript = Transcript(base)
        val reader = WavReader(file, from)
        try {
            Engine.use(app, s.mode, app.level) { recognizer ->
                s.loading = false
                app.changed()
                val decoder = SherpaDecoder(recognizer)
                var saved = SystemClock.elapsedRealtime()
                var shown = 0L
                try {
                    transcribe(reader, decoder, transcript, { writer.samples }, { ended }, { cancelled }) {
                        s.text = transcript.committed
                        s.partial = transcript.separator() + transcript.partial
                        s.decoded = reader.position
                        val now = SystemClock.elapsedRealtime()
                        if (now - shown > 100) {
                            shown = now
                            app.changed()
                        }
                        if (now - saved > 5000) {
                            saved = now
                            save(transcript.full())
                        }
                    }
                } finally {
                    s.text = transcript.full()
                    s.partial = ""
                    decoder.release()
                }
            }
        } finally {
            reader.close()
        }
        while (!ended) Thread.sleep(20) // after a cancel the producer may need a moment
    }

    private fun save(text: String) {
        val s = session
        if (text.isBlank()) return
        val ms = writer.samples * 1000 / SAMPLE_RATE
        if (s.entryId == 0L) s.entryId = app.store.insert(text, s.mode, s.fileName, ms, s.audio!!.name)
        else app.store.update(s.entryId, text, ms)
    }

    private fun finish() {
        val s = session
        s.recorded = if (::writer.isInitialized) writer.samples else 0
        val nothing = s.text.isBlank() && s.entryId == 0L
        if (nothing && (error == null || uri != null || s.recorded == 0L)) {
            s.audio?.delete()
            s.clear(error ?: if (cancelled) null else R.string.no_speech)
            return
        }
        if (s.text.isBlank()) {
            if (s.entryId == 0L) {
                s.entryId = app.store.insert("", s.mode, s.fileName, s.recorded * 1000 / SAMPLE_RATE, s.audio!!.name)
            }
        } else {
            save(s.text)
        }
        app.prune(except = s.entryId)
        s.message = error
        s.phase = Phase.DONE
    }

    private fun produce() {
        try {
            if (uri == null) record() else import(uri)
        } catch (e: Throwable) {
            Log.e(TAG, "Audio failed", e)
            error = when (e) {
                is UserError -> e.text
                is IOException -> R.string.error_storage
                else -> if (uri == null) R.string.error_microphone else R.string.error_open_file
            }
        } finally {
            try {
                writer.close()
            } catch (e: IOException) {
                error = R.string.error_storage
            }
            if (session.phase == Phase.RECORDING) session.phase = Phase.FINISHING
            ended = true
            app.changed()
        }
    }

    private fun record() {
        val (mic, rate) = openMicrophone()
        try {
            mic.startRecording()
            if (mic.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw UserError(R.string.error_microphone)
            val resampler = if (rate == SAMPLE_RATE) null else Resampler(rate)
            val buf = ShortArray(rate / 20) // 50 ms
            var blocks = 0
            while (!stopped) {
                val n = mic.read(buf, 0, buf.size)
                if (n < 0) throw UserError(R.string.error_microphone)
                app.levels.add(loudness(buf, n))
                if (resampler == null) {
                    writer.write(buf, n)
                } else {
                    val pcm = toPcm16(resampler.process(FloatArray(n) { buf[it] / 32768f }))
                    writer.write(pcm, pcm.size)
                }
                session.recorded = writer.samples
                if (++blocks % 100 == 0) writer.sync()
                if (blocks % 4 == 0) app.changed()
            }
        } finally {
            mic.release()
        }
    }

    @Suppress("MissingPermission") // checked before the job starts
    private fun openMicrophone(): Pair<AudioRecord, Int> {
        for (rate in intArrayOf(SAMPLE_RATE, 48000, 44100)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val mic = try {
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate * 2 * 2), // 2 s
                )
            } catch (e: IllegalArgumentException) {
                continue
            }
            if (mic.state == AudioRecord.STATE_INITIALIZED) return mic to rate
            mic.release()
        }
        throw UserError(R.string.error_microphone)
    }

    private fun import(uri: Uri) {
        AudioImport(app, uri).run(
            onDuration = { session.expected = it * SAMPLE_RATE / 1000 },
            cancelled = { cancelled },
        ) { pcm ->
            writer.write(pcm, pcm.size)
            session.recorded = writer.samples
        }
        session.expected = writer.samples
    }

    private companion object {
        const val TAG = "Job"
    }
}
