package com.g1ya777.mmeslay

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import kotlin.concurrent.thread

class MainActivity : Activity() {
    val app get() = application as App

    private var tab = 0 // 0 streaming, 1 causal, 2 notes
    var openEntry: Long? = null
    var showHistory = false
    private var exportEntry = 0L
    private var waiting: Mode? = null // wants to record once the microphone is allowed

    private lateinit var content: FrameLayout
    private lateinit var nav: LinearLayout
    private lateinit var title: TextView
    private lateinit var speed: TextView
    private lateinit var lock: ImageView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        state?.let {
            tab = it.getInt("tab")
            openEntry = it.getLong("entry").takeIf { id -> id != 0L }
            showHistory = it.getBoolean("history")
            exportEntry = it.getLong("export")
            waiting = Mode.values().getOrNull(it.getInt("waiting", -1))
        }
        requestedOrientation = app.lockedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_USER

        content = FrameLayout(this)
        nav = row(Gravity.CENTER).apply { setBackgroundColor(color(R.color.surface)) }
        setContentView(column().apply {
            setBackgroundColor(color(R.color.background))
            put(topBar(), w = MATCH)
            put(content, w = MATCH, h = 0, weight = 1f)
            put(nav, w = MATCH)
        })
        show(tab)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("tab", tab)
        out.putLong("entry", openEntry ?: 0)
        out.putBoolean("history", showHistory)
        out.putLong("export", exportEntry)
        out.putInt("waiting", waiting?.ordinal ?: -1)
    }

    override fun onStart() {
        super.onStart()
        app.listener = { (content.getChildAt(0) as? NotesPane)?.refresh() ?: render() }
        render()
        preload()
    }

    override fun onStop() {
        app.listener = null
        (content.getChildAt(0) as? NotesPane)?.stop()
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab == 2 && openEntry != null) {
            openEntry = null
            render()
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    // ---- frame ----

    private fun topBar(): View {
        title = label("", 20f, bold = true)
        speed = label("", 14f, R.color.accent, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(40)
            setPadding(dp(14), 0, dp(10), 0)
            background = pressable(R.color.accent_soft, 20)
            compoundDrawablePadding = dp(2)
            setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, icon(R.drawable.ic_down, R.color.accent), null)
            setOnClickListener { chooseSpeed() }
        }
        lock = iconButton(R.drawable.ic_lock_open, R.string.lock_rotation) { toggleLock() }
        showSpeed()
        showLock()
        return row().apply {
            setPadding(dp(20), dp(if (landscape) 0 else 4), dp(4), dp(if (landscape) 0 else 4))
            put(title, w = 0, weight = 1f)
            put(speed)
            put(lock, start = 4)
        }
    }

    private fun showSpeed() {
        speed.text = getString(app.level.title)
        speed.contentDescription = getString(R.string.speed_is, getString(app.level.title))
    }

    private fun chooseSpeed() {
        val menu = PopupMenu(this, speed)
        Level.values().forEach {
            menu.menu.add(0, it.ordinal, it.ordinal, getString(it.title) + " – " + getString(it.hint)).isChecked = it == app.level
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener {
            app.level = Level.values()[it.itemId]
            showSpeed()
            if (app.job != null) toast(R.string.speed_later)
            preload()
            true
        }
        menu.show()
    }

    private fun toggleLock() {
        app.lockedOrientation = when {
            app.lockedOrientation != null -> null
            landscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        requestedOrientation = app.lockedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_USER
        showLock()
        toast(
            when {
                app.lockedOrientation == null -> R.string.rotation_free
                landscape -> R.string.locked_landscape
                else -> R.string.locked_portrait
            },
        )
    }

    private fun showLock() {
        val locked = app.lockedOrientation != null
        lock.setImageDrawable(if (locked) icon(R.drawable.ic_lock, R.color.accent) else icon(R.drawable.ic_lock_open, R.color.muted))
        lock.contentDescription = getString(if (locked) R.string.unlock_rotation else R.string.lock_rotation)
    }

    private fun show(to: Int) {
        tab = to
        content.removeAllViews()
        content.addView(
            when (to) {
                0 -> RecordPane(this, Mode.STREAMING)
                1 -> RecordPane(this, Mode.CAUSAL)
                else -> NotesPane(this)
            },
            FrameLayout.LayoutParams(MATCH, MATCH),
        )
        val names = listOf(R.string.streaming, R.string.causal, R.string.notes)
        val icons = listOf(R.drawable.ic_streaming, R.drawable.ic_causal, R.drawable.ic_notes)
        title.text = getString(names[to])
        nav.removeAllViews()
        for (i in names.indices) nav.put(navItem(names[i], icons[i], i), w = 0, weight = 1f)
        render()
    }

    private fun navItem(name: Int, image: Int, index: Int): View {
        val selected = index == tab
        val tint = if (selected) R.color.accent else R.color.muted
        return label(getString(name), 13f, tint, bold = true).apply {
            val picture = icon(image, tint)
            if (landscape) {
                setCompoundDrawablesRelativeWithIntrinsicBounds(picture, null, null, null)
                compoundDrawablePadding = dp(8)
            } else {
                setCompoundDrawablesRelativeWithIntrinsicBounds(null, picture, null, null)
                compoundDrawablePadding = dp(2)
            }
            gravity = Gravity.CENTER
            minHeight = dp(if (landscape) 48 else 60)
            val side = dp(if (landscape) 24 else 4)
            setPadding(side, dp(8), side, dp(8))
            background = pressable(null, 16)
            isSelected = selected
            setOnClickListener {
                if (index == 2) openEntry = null
                if (index != tab || index == 2) show(index)
                preload()
            }
            // In landscape a full-width label would push its icon to the far edge.
            layoutParams = LinearLayout.LayoutParams(WRAP, WRAP)
        }.let { v -> FrameLayout(this).apply { addView(v, FrameLayout.LayoutParams(if (landscape) WRAP else MATCH, WRAP, Gravity.CENTER)) } }
    }

    private fun render() {
        when (val pane = content.getChildAt(0)) {
            is RecordPane -> pane.render()
            is NotesPane -> pane.render()
        }
        val reading = tab == 0 && app.sessions.getValue(Mode.STREAMING).phase == Phase.RECORDING
        if (reading) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun preload() {
        val mode = Mode.values().getOrNull(tab) ?: return
        if (app.job == null) Engine.preload(app, mode, app.level)
    }

    // ---- actions used by the panes ----

    fun record(session: Session) {
        if (busy()) return
        val missing = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            missing += Manifest.permission.RECORD_AUDIO
            if (Build.VERSION.SDK_INT >= 33) missing += "android.permission.POST_NOTIFICATIONS"
        }
        if (missing.isEmpty()) {
            RecorderService.start(app, session)
        } else {
            waiting = session.mode
            requestPermissions(missing.toTypedArray(), ASK_MIC)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        val mode = waiting ?: return
        waiting = null
        if (code != ASK_MIC || results.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            record(app.sessions.getValue(mode))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.mic_title)
            .setMessage(R.string.mic_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.open_settings) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            }
            .show()
    }

    private fun busy(): Boolean {
        if (app.job == null) return false
        toast(R.string.busy)
        return true
    }

    fun pickAudio() {
        if (busy()) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("audio/*", "video/*", "application/ogg"))
        launch(pick, PICK_AUDIO)
    }

    fun exportText(entry: Entry) {
        exportEntry = entry.id
        val name = entry.text.split(' ').take(5).joinToString(" ").take(40).ifBlank { "transcript" }
        val create = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "$name.txt")
        launch(create, EXPORT)
    }

    private fun launch(intent: Intent, code: Int) {
        try {
            startActivityForResult(intent, code)
        } catch (e: ActivityNotFoundException) {
            toast(R.string.no_files_app)
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data
        if (result != RESULT_OK || uri == null) return
        when (code) {
            PICK_AUDIO -> if (!busy()) {
                RecorderService.start(app, app.sessions.getValue(Mode.CAUSAL), uri, displayName(uri))
                show(1)
            }
            EXPORT -> {
                val text = app.store.get(exportEntry)?.text ?: return
                thread {
                    val ok = try {
                        contentResolver.openOutputStream(uri)!!.use { it.write((text + "\n").toByteArray()) }
                        true
                    } catch (e: IOException) {
                        false
                    }
                    runOnUiThread { toast(if (ok) R.string.exported else R.string.error_storage) }
                }
            }
        }
    }

    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: RuntimeException) {
        null
    } ?: getString(R.string.audio_file)

    fun openNote(id: Long) {
        app.store.get(id)?.let { showHistory = !it.starred }
        openEntry = id
        show(2)
    }

    fun copy(text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
        if (Build.VERSION.SDK_INT < 33) toast(R.string.copied) // newer phones show their own message
    }

    fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    private companion object {
        const val ASK_MIC = 1
        const val PICK_AUDIO = 2
        const val EXPORT = 3
    }
}
