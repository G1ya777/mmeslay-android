package com.g1ya777.mmeslay

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File

enum class Phase { IDLE, RECORDING, FINISHING, DONE }

/** What one mode is doing now. Written by the job, read by the screen. */
class Session(val mode: Mode) {
    @Volatile var phase = Phase.IDLE
    @Volatile var text = ""
    @Volatile var partial = ""
    @Volatile var audio: File? = null
    @Volatile var entryId = 0L
    @Volatile var starred = false
    @Volatile var fromFile = false
    @Volatile var fileName: String? = null
    @Volatile var loading = false
    @Volatile var recorded = 0L // samples
    @Volatile var decoded = 0L
    @Volatile var expected = 0L
    @Volatile var message: Int? = null

    fun clear(message: Int? = null) {
        phase = Phase.IDLE
        text = ""
        partial = ""
        audio = null
        entryId = 0
        starred = false
        fromFile = false
        fileName = null
        loading = false
        recorded = 0
        decoded = 0
        expected = 0
        this.message = message
    }
}

class App : Application() {
    lateinit var store: Store
        private set
    lateinit var audioDir: File
        private set
    val sessions = Mode.values().associateWith { Session(it) }
    val levels = LevelMeter()

    @Volatile
    var job: Job? = null

    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("settings", Context.MODE_PRIVATE) }

    /** Called on the main thread whenever a session or the store changed. */
    var listener: (() -> Unit)? = null
    private val notify = Runnable { listener?.invoke() }

    var level: Level
        get() = Level.values().firstOrNull { it.name == prefs.getString("level", null) } ?: Level.ACCURATE
        set(v) = prefs.edit().putString("level", v.name).apply()

    var historySize: Int
        get() = prefs.getInt("history", 10)
        set(v) = prefs.edit().putInt("history", v).apply()

    /** null when rotation is free, otherwise the locked ActivityInfo orientation. */
    var lockedOrientation: Int?
        get() = prefs.getInt("orientation", -99).takeIf { it != -99 }
        set(v) = prefs.edit().putInt("orientation", v ?: -99).apply()

    override fun onCreate() {
        super.onCreate()
        audioDir = File(filesDir, "audio").apply { mkdirs() }
        store = Store(this, audioDir)
        store.onRemoved = { id -> sessions.values.filter { it.entryId == id }.forEach { it.clear() } }
        store.removeOrphans()
    }

    fun changed() {
        main.removeCallbacks(notify)
        main.post(notify)
    }

    fun prune(except: Long = 0) = store.prune(historySize, except)

    /** The entry being written right now; the lists leave it out. */
    fun activeEntry(): Long = job?.session?.entryId ?: 0
}

/** The last few seconds of loudness, for the wave. */
class LevelMeter {
    private val ring = FloatArray(SIZE)
    private var next = 0

    @Synchronized
    fun add(v: Float) {
        ring[next] = v
        next = (next + 1) % SIZE
    }

    @Synchronized
    fun clear() = ring.fill(0f)

    /** Newest last. */
    @Synchronized
    fun copy(into: FloatArray) {
        for (i in into.indices) into[i] = ring[(next - into.size + i + SIZE) % SIZE]
    }

    companion object {
        const val SIZE = 256
    }
}
