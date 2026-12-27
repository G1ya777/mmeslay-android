package com.g1ya777.mmeslay

import android.app.AlertDialog
import android.content.Intent
import android.media.MediaPlayer
import android.text.TextUtils
import android.text.format.DateUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** Saved notes and the history, plus the page for a single transcript. */
class NotesPane(private val act: MainActivity) : FrameLayout(act) {
    private val app = act.app
    private var entries: List<Entry> = emptyList()
    private var shown: Any? = null
    private var player: Player? = null
    private var lastActive = 0L

    init {
        render()
    }

    /** For the many small updates during a recording: only acts when an entry came or went. */
    fun refresh() {
        if (app.activeEntry() != lastActive) render()
    }

    fun render() {
        lastActive = app.activeEntry()
        val open = act.openEntry?.let { app.store.get(it) }
        if (open == null) act.openEntry = null
        val list = if (open == null) app.store.list(starred = !act.showHistory).filter { it.id != lastActive } else emptyList()
        val key = listOf(open, list, act.showHistory, app.historySize)
        if (key == shown) return
        shown = key
        entries = list
        release()
        removeAllViews()
        addView(if (open != null) detail(open) else list(), LayoutParams(MATCH, MATCH))
    }

    /** Frees the audio player; the next render builds a new one. */
    fun stop() {
        release()
        shown = null
    }

    private fun release() {
        player?.release()
        player = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }

    private fun list(): View {
        val tabs = act.row()
        tabs.setPadding(act.dp(16), act.dp(4), act.dp(8), act.dp(4))
        tabs.put(tab(R.string.notes, !act.showHistory) { act.showHistory = false; render() })
        tabs.put(tab(R.string.history, act.showHistory) { act.showHistory = true; render() }, start = 8)
        tabs.put(View(act), w = 0, h = 1, weight = 1f)
        if (act.showHistory) {
            tabs.put(act.label(act.getString(R.string.keeps_last, app.historySize), 14f, R.color.accent, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = act.dp(48)
                setPadding(act.dp(12), 0, act.dp(12), 0)
                background = act.pressable(null, 24)
                setOnClickListener { chooseSize(it) }
            })
        }
        val body: View = if (entries.isEmpty()) {
            act.label(act.getString(if (act.showHistory) R.string.history_empty else R.string.notes_empty), 16f, R.color.muted).apply {
                gravity = Gravity.CENTER
                setPadding(act.dp(40), 0, act.dp(40), act.dp(40))
            }
        } else {
            ListView(act).apply {
                adapter = Rows()
                divider = null
                selector = act.pressable(null, 0)
                setPadding(0, 0, 0, act.dp(12))
                clipToPadding = false
                setOnItemClickListener { _, _, i, _ -> act.openNote(entries[i].id) }
            }
        }
        return act.column().apply {
            put(tabs, w = MATCH)
            put(body, w = MATCH, h = 0, weight = 1f)
        }
    }

    private fun tab(text: Int, selected: Boolean, onClick: () -> Unit) =
        act.label(act.getString(text), 15f, if (selected) R.color.accent else R.color.muted, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = act.dp(48)
            minWidth = act.dp(72)
            setPadding(act.dp(16), 0, act.dp(16), 0)
            background = act.pressable(if (selected) R.color.accent_soft else null, 24)
            isSelected = selected
            setOnClickListener { onClick() }
        }

    private fun chooseSize(anchor: View) {
        val menu = PopupMenu(act, anchor)
        val sizes = intArrayOf(5, 10, 20, 50)
        sizes.forEachIndexed { i, n -> menu.menu.add(0, i, i, act.getString(R.string.keep_last, n)) }
        menu.setOnMenuItemClickListener {
            setSize(sizes[it.itemId])
            true
        }
        menu.show()
    }

    private fun setSize(n: Int) {
        val apply = {
            app.historySize = n
            app.prune(except = app.activeEntry())
            render()
        }
        val lost = app.store.list(starred = false).size - n
        if (lost <= 0) return apply()
        AlertDialog.Builder(act)
            .setTitle(act.getString(R.string.keep_last, n))
            .setMessage(act.resources.getQuantityString(R.plurals.history_shrink, lost, lost))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> apply() }
            .show()
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = entries.size
        override fun getItem(i: Int) = entries[i]
        override fun getItemId(i: Int) = entries[i].id

        override fun getView(i: Int, old: View?, parent: ViewGroup?): View {
            val view = old as? LinearLayout ?: act.row().apply {
                setPadding(act.dp(20), act.dp(10), act.dp(8), act.dp(10))
                put(act.column(Gravity.START).apply {
                    put(act.label("", 17f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
                    put(act.label("", 13f, R.color.muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, top = 4)
                }, w = 0, weight = 1f)
                // A focusable child would swallow taps on the rest of the row.
                put(act.iconButton(R.drawable.ic_star, R.string.save_note) {}.apply { isFocusable = false }, start = 8)
            }
            val entry = entries[i]
            val texts = view.getChildAt(0) as LinearLayout
            (texts.getChildAt(0) as TextView).text = entry.text.ifBlank { act.getString(R.string.no_text) }
            (texts.getChildAt(1) as TextView).text = meta(entry)
            (view.getChildAt(1) as ImageView).apply {
                setStar(this, entry)
                setOnClickListener { toggle(entry) }
            }
            return view
        }
    }

    private fun setStar(view: ImageView, entry: Entry) {
        view.setImageDrawable(
            if (entry.starred) act.icon(R.drawable.ic_star, R.color.star) else act.icon(R.drawable.ic_star_outline, R.color.muted),
        )
        view.contentDescription = act.getString(if (entry.starred) R.string.unstar else R.string.save_note)
    }

    private fun toggle(entry: Entry) {
        app.store.setStarred(entry.id, !entry.starred)
        app.sessions.values.filter { it.entryId == entry.id }.forEach { it.starred = !entry.starred }
        if (entry.starred) app.prune(except = entry.id)
        act.toast(if (entry.starred) R.string.moved_history else R.string.moved_notes)
        render()
    }

    private fun meta(e: Entry): String {
        val date = DateUtils.getRelativeDateTimeString(
            act, e.createdAt, DateUtils.MINUTE_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0,
        )
        val source = e.fileName ?: act.getString(if (e.mode == Mode.STREAMING.name) R.string.streaming else R.string.causal)
        return "${clock(e.durationMs)} · $date · $source"
    }

    private fun detail(e: Entry): View {
        val bar = act.row()
        bar.setPadding(act.dp(4), 0, act.dp(4), 0)
        bar.put(act.iconButton(R.drawable.ic_back, R.string.back) { act.openEntry = null; render() })
        bar.put(View(act), w = 0, h = 1, weight = 1f)
        bar.put(act.iconButton(R.drawable.ic_copy, R.string.copy) { act.copy(e.text) })
        bar.put(act.iconButton(R.drawable.ic_share, R.string.share) { share(e) })
        bar.put(act.iconButton(R.drawable.ic_download, R.string.save_txt) { act.exportText(e) })
        bar.put(act.iconButton(R.drawable.ic_star, R.string.save_note) { toggle(e) }.also { setStar(it, e) })
        bar.put(act.iconButton(R.drawable.ic_delete, R.string.delete) { confirmDelete(e) })

        val body = act.column(Gravity.START)
        body.setPadding(act.dp(20), act.dp(4), act.dp(20), act.dp(24))
        body.put(act.label(meta(e), 13f, R.color.muted))
        body.put(act.label(e.text.ifBlank { act.getString(R.string.no_text) }, 20f).apply {
            setLineSpacing(0f, 1.3f)
            setTextIsSelectable(true)
        }, w = MATCH, top = 12)

        return act.column().apply {
            put(bar, w = MATCH)
            put(ScrollView(act).apply { addView(body, LayoutParams(MATCH, WRAP)) }, w = MATCH, h = 0, weight = 1f)
            val file = app.store.audioFile(e)
            if (file.exists()) {
                val p = Player(file.path)
                player = p
                put(p.view, w = MATCH)
            }
        }
    }

    private fun share(e: Entry) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.text)
        act.startActivity(Intent.createChooser(send, act.getString(R.string.share)))
    }

    private fun confirmDelete(e: Entry) {
        AlertDialog.Builder(act)
            .setTitle(R.string.delete_title)
            .setMessage(R.string.delete_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ ->
                release()
                app.store.delete(e.id)
                act.openEntry = null
                render()
            }
            .show()
    }

    private inner class Player(private val path: String) {
        private var media: MediaPlayer? = null
        private val time = act.label("", 13f, R.color.muted).apply { fontFeatureSettings = "tnum" }
        private val seek = SeekBar(act)
        private val button = act.iconButton(R.drawable.ic_play, R.string.play, R.color.accent) { toggle() }
        private val tick = object : Runnable {
            override fun run() {
                val m = media ?: return
                show(m.currentPosition)
                if (m.isPlaying) seek.postDelayed(this, 200)
            }
        }
        val view = act.row().apply {
            setPadding(act.dp(8), act.dp(4), act.dp(20), act.dp(4))
            setBackgroundColor(act.color(R.color.surface))
            put(button)
            put(seek, w = 0, weight = 1f)
            put(time)
        }

        init {
            try {
                media = MediaPlayer().apply {
                    setDataSource(path)
                    prepare()
                    setOnCompletionListener { playing(false); it.seekTo(0); show(0) }
                }
                seek.max = media!!.duration
            } catch (e: Exception) {
                Log.w("Player", "Cannot play $path", e)
                media?.release()
                media = null
                button.isEnabled = false
                seek.isEnabled = false
            }
            show(0)
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {
                    if (user) media?.seekTo(p)
                }

                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        }

        private fun toggle() {
            val m = media ?: return
            if (m.isPlaying) m.pause() else m.start()
            playing(m.isPlaying)
            seek.post(tick)
        }

        private fun playing(on: Boolean) {
            button.setImageDrawable(act.icon(if (on) R.drawable.ic_pause else R.drawable.ic_play, R.color.accent))
            button.contentDescription = act.getString(if (on) R.string.pause else R.string.play)
        }

        private fun show(ms: Int) {
            seek.progress = ms
            time.text = "${clock(ms.toLong())} / ${clock(seek.max.toLong())}"
        }

        fun release() {
            seek.removeCallbacks(tick)
            media?.release()
            media = null
        }
    }
}
