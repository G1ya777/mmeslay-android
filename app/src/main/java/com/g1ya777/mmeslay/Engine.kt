package com.g1ya777.mmeslay

import android.content.Context
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.OnlineLMConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/** Speed / accuracy trade-offs. */
enum class Level(val paths: Int, val lm: Boolean, val title: Int, val hint: Int) {
    ACCURATE(4, true, R.string.level_accurate, R.string.level_accurate_hint),
    BALANCED(2, true, R.string.level_balanced, R.string.level_balanced_hint),
    FAST(1, false, R.string.level_fast, R.string.level_fast_hint),
}

/** The encoder is exported twice: small steps for live text, large steps for accuracy. */
enum class Mode(val encoder: String) {
    STREAMING("encoder-c32.int8.onnx"),
    CAUSAL("encoder-c64.int8.onnx"),
}

/** Keeps one recognizer in memory. Two would not fit comfortably on older phones. */
object Engine {
    private const val LM_SCALE = 0.2f // best on dev, see the Mmeslay-streaming README

    private val lock = ReentrantLock()
    private var loaded: OnlineRecognizer? = null
    private var loadedFor: Pair<Mode, Level>? = null

    fun <T> use(ctx: Context, mode: Mode, level: Level, block: (OnlineRecognizer) -> T): T =
        lock.withLock { block(get(ctx, mode, level)) }

    /** Loads ahead of time so the first recording does not wait. Does nothing if the engine is busy. */
    fun preload(ctx: Context, mode: Mode, level: Level) {
        thread(name = "preload") {
            if (!lock.tryLock()) return@thread
            try {
                get(ctx, mode, level)
            } catch (e: Throwable) {
                android.util.Log.w("Engine", "Preload failed", e) // the recording reports it
            } finally {
                lock.unlock()
            }
        }
    }

    private fun get(ctx: Context, mode: Mode, level: Level): OnlineRecognizer {
        loaded?.let { if (loadedFor == mode to level) return it }
        loaded?.release()
        loaded = null
        loadedFor = null
        fun path(name: String) = unpacked(ctx, name).path
        val config = OnlineRecognizerConfig(
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(encoder = path(mode.encoder), decoder = path(DECODER), joiner = path(JOINER)),
                tokens = path(TOKENS),
                numThreads = if (Runtime.getRuntime().availableProcessors() >= 8) 4 else 2,
                modelType = "zipformer2",
            ),
            lmConfig = if (level.lm) OnlineLMConfig(model = path(LM), scale = LM_SCALE) else OnlineLMConfig(),
            // Pauses only reset the search so long recordings stay fast; the text continues.
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0f),
                rule2 = EndpointRule(true, 2.0f, 0f),
                rule3 = EndpointRule(true, 1.0f, 20f),
            ),
            enableEndpoint = true,
            decodingMethod = if (level.paths > 1) "modified_beam_search" else "greedy_search",
            maxActivePaths = level.paths,
        )
        return OnlineRecognizer(null, config).also {
            loaded = it
            loadedFor = mode to level
        }
    }

    /**
     * Copies a model file out of the APK the first time it is needed. sherpa-onnx can also read
     * from the APK directly, but then it ignores the language model without any warning (v1.13.6,
     * OnlineRecognizerTransducerImpl).
     */
    private fun unpacked(ctx: Context, name: String): File {
        val version = ctx.assets.open("model/version.txt").use { it.readBytes().decodeToString().trim() }
        val root = File(ctx.noBackupFilesDir, "model")
        val dir = File(root, version)
        if (!dir.exists()) {
            root.deleteRecursively() // models of an older version of the app
            if (!dir.mkdirs()) throw IOException("Cannot create $dir")
        }
        val file = File(dir, name)
        if (!file.exists()) {
            val part = File(dir, "$name.part")
            ctx.assets.open("model/$name").use { input -> part.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (!part.renameTo(file)) throw IOException("Cannot create $file")
        }
        return file
    }

    private const val DECODER = "decoder.onnx"
    private const val JOINER = "joiner.int8.onnx"
    private const val TOKENS = "tokens.txt"
    private const val LM = "lm.int8.onnx"
}

class SherpaDecoder(private val recognizer: OnlineRecognizer) : LiveDecoder {
    private val stream = recognizer.createStream()
    private var result = recognizer.getResult(stream)

    override fun accept(samples: FloatArray) = stream.acceptWaveform(samples, SAMPLE_RATE)
    override fun finish() = stream.inputFinished()

    override fun decode(stop: () -> Boolean) {
        var changed = false
        while (!stop() && recognizer.isReady(stream)) {
            recognizer.decode(stream)
            changed = true
        }
        if (changed) result = recognizer.getResult(stream)
    }

    override fun text() = result.text
    override fun startsWord() = result.tokens.firstOrNull()?.let { it.startsWith(" ") || it.startsWith("▁") } ?: true
    override fun isEndpoint() = recognizer.isEndpoint(stream)

    override fun reset() {
        recognizer.reset(stream)
        result = recognizer.getResult(stream)
    }

    fun release() = stream.release()
}
