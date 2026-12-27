package com.g1ya777.mmeslay

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/** The Streaming and Causal screens. They differ only in what is shown while recording. */
class RecordPane(private val act: MainActivity, private val mode: Mode) : FrameLayout(act) {
    private val app = act.app
    private val session = app.sessions.getValue(mode)
    private val live = mode == Mode.STREAMING

    private var shown: List<Any?>? = null
    private var transcript: TextView? = null
    private var scroll: ScrollView? = null
    private var timer: TextView? = null
    private var status: TextView? = null
    private var progress: ProgressBar? = null

    init {
        render()
    }

    fun render() {
        val key = listOf(session.phase, session.message, session.starred, session.fromFile)
        if (key != shown) {
            shown = key
            transcript = null
            scroll = null
            timer = null
            status = null
            progress = null
            removeAllViews()
            addView(
                when (session.phase) {
                    Phase.IDLE -> idle()
                    Phase.RECORDING -> recording()
                    Phase.FINISHING -> finishing()
                    Phase.DONE -> done()
                },
                LayoutParams(MATCH, MATCH),
            )
        }
        refresh()
    }

    private fun refresh() {
        transcript?.let { view ->
            val text = session.text
            val partial = session.partial
            val old = view.text
            if (old.length != text.length + partial.length || old.toString() != text + partial) {
                val atEnd = scroll?.let { it.scrollY + it.height >= (it.getChildAt(0)?.height ?: 0) - act.dp(48) } ?: false
                val span = SpannableString(text + partial)
                span.setSpan(
                    ForegroundColorSpan(act.color(R.color.muted)), text.length, span.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                view.text = span
                if (atEnd && session.phase != Phase.DONE) scroll?.post { scroll?.fullScroll(View.FOCUS_DOWN) }
            }
        }
        timer?.text = clock(session.recorded * 1000 / SAMPLE_RATE)
        val behind = (session.recorded - session.decoded) / SAMPLE_RATE
        when (session.phase) {
            Phase.RECORDING -> status?.text = when {
                session.loading -> act.getString(R.string.loading_model)
                !live -> act.getString(R.string.causal_recording)
                behind >= 5 -> act.getString(R.string.behind, clock(behind * 1000))
                else -> ""
            }
            Phase.FINISHING -> {
                val total = maxOf(session.expected, session.recorded)
                val percent = if (total > 0) (session.decoded * 100 / total).toInt().coerceIn(0, 100) else 0
                progress?.isIndeterminate = session.loading || total == 0L
                progress?.progress = percent
                status?.text =
                    if (session.loading) act.getString(R.string.loading_model) else act.getString(R.string.transcribing, percent)
            }
            else -> Unit
        }
    }

    private fun idle(): View {
        val land = act.landscape
        val start = act.roundButton(R.drawable.ic_mic, R.string.start, R.color.accent, if (land) 104 else 128) { act.record(session) }
        val texts = act.column(if (land) Gravity.START else Gravity.CENTER_HORIZONTAL)
        session.message?.let { texts.put(notice(it), top = 0) }
        texts.put(act.label(act.getString(R.string.start), 20f, bold = true), top = 8)
        texts.put(
            act.label(act.getString(if (live) R.string.streaming_hint else R.string.causal_hint), 15f, R.color.muted).apply {
                gravity = if (land) Gravity.START else Gravity.CENTER
                maxWidth = act.dp(300)
            },
            top = 4,
        )
        if (!live) {
            texts.put(act.textButton(R.string.open_file, R.drawable.ic_file) { act.pickAudio() }, top = if (land) 16 else 28)
        }
        val box = if (land) act.row(Gravity.CENTER) else act.column(Gravity.CENTER)
        box.setPadding(act.dp(24), act.dp(8), act.dp(24), act.dp(8))
        box.addView(start)
        box.put(texts, top = if (land) 0 else 16, start = if (land) 32 else 0)
        return ScrollView(act).apply {
            isFillViewport = true
            addView(box, LayoutParams(MATCH, WRAP))
        }
    }

    private fun recording(): View {
        val time = act.label("", if (live) 18f else 48f, bold = true).apply {
            typeface = Typeface.create(if (live) "sans-serif-medium" else "sans-serif-light", Typeface.NORMAL)
            fontFeatureSettings = "tnum"
        }
        timer = time
        val state = act.label("", 14f, R.color.muted).apply { gravity = Gravity.CENTER }
        status = state

        val body: View = if (live) {
            transcriptView(selectable = false)
        } else {
            act.column(Gravity.CENTER).apply {
                setPadding(act.dp(24), 0, act.dp(24), 0)
                put(time)
                put(state, top = 8)
            }
        }
        val controls = act.column(Gravity.CENTER_HORIZONTAL or if (act.landscape) Gravity.CENTER_VERTICAL else Gravity.BOTTOM)
        controls.setPadding(act.dp(20), act.dp(8), act.dp(20), act.dp(12))
        if (live) {
            controls.put(time)
            controls.put(state, w = MATCH)
        }
        controls.put(WaveView(act, app.levels), w = MATCH, h = act.dp(if (act.landscape) 48 else 72), top = 4)
        controls.put(
            act.roundButton(R.drawable.ic_stop, R.string.stop, R.color.record, 72) { app.job?.stop() },
            w = act.dp(72), h = act.dp(72), top = 8,
        )
        return split(body, controls)
    }

    private fun finishing(): View {
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        progress = bar
        val state = act.label("", 15f)
        status = state
        val controls = act.column(Gravity.CENTER)
        controls.setPadding(act.dp(20), act.dp(8), act.dp(20), act.dp(16))
        session.fileName?.let {
            controls.put(act.label(it, 14f, R.color.muted).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        }
        controls.put(state, top = 4)
        controls.put(bar, w = MATCH, top = 8)
        controls.put(act.textButton(R.string.stop_here) { app.job?.cancel() }, top = 12)
        // Causal recordings stay hidden until they are ready; files show their text as it comes.
        val body = if (live || session.fromFile) transcriptView(selectable = false) else View(act)
        return split(body, controls)
    }

    private fun done(): View {
        val controls = act.column(Gravity.CENTER)
        controls.setPadding(act.dp(12), act.dp(8), act.dp(12), act.dp(12))
        session.message?.let { controls.put(notice(it)) }
        val meta = clock(session.recorded * 1000 / SAMPLE_RATE) + " · " +
            act.getString(if (session.starred) R.string.in_notes else R.string.in_history)
        controls.put(act.label(meta, 13f, R.color.muted).apply { gravity = Gravity.CENTER })

        val actions = ArrayList<View>()
        if (!session.fromFile) {
            actions += act.action(R.drawable.ic_mic, R.string.resume, R.color.on_accent, R.color.accent) { act.record(session) }
        }
        actions += act.action(R.drawable.ic_copy, R.string.copy) { act.copy(session.text) }
        actions += if (session.starred) {
            act.action(R.drawable.ic_check, R.string.saved, R.color.accent) { act.openNote(session.entryId) }
        } else {
            act.action(R.drawable.ic_star_outline, R.string.save_note) {
                app.store.setStarred(session.entryId, true)
                session.starred = true
                render()
            }
        }
        actions += act.action(R.drawable.ic_restart, R.string.restart) { confirmRestart() }
        actions.chunked(if (act.landscape) 2 else 4).forEach { group ->
            val row = act.row()
            group.forEachIndexed { i, v -> row.put(v, w = 0, weight = 1f, start = if (i == 0) 0 else 6) }
            controls.put(row, w = MATCH, top = 8)
        }
        return split(transcriptView(selectable = true), controls)
    }

    private fun confirmRestart() {
        AlertDialog.Builder(act)
            .setTitle(R.string.restart_title)
            .setMessage(
                if (session.starred) act.getString(R.string.restart_saved)
                else act.getString(R.string.restart_history, app.historySize),
            )
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.restart) { _, _ ->
                if (app.job?.session !== session) session.clear()
                render()
            }
            .show()
    }

    private fun transcriptView(selectable: Boolean): View {
        val text = act.label("", 20f).apply {
            setLineSpacing(0f, 1.3f)
            setPadding(act.dp(20), act.dp(12), act.dp(20), act.dp(20))
            setTextIsSelectable(selectable)
            hint = if (selectable) act.getString(R.string.no_text) else act.getString(R.string.listening)
            setHintTextColor(act.color(R.color.muted))
        }
        transcript = text
        return ScrollView(act).apply {
            isFillViewport = true
            addView(text, LayoutParams(MATCH, WRAP))
            scroll = this
        }
    }

    private fun notice(text: Int) = act.label(act.getString(text), 14f, R.color.record).apply {
        gravity = Gravity.CENTER
        maxWidth = act.dp(320)
        setPadding(0, 0, 0, act.dp(8))
    }

    /** Text above the controls in portrait, beside them in landscape. */
    private fun split(body: View, controls: LinearLayout): View =
        if (act.landscape) {
            act.row().apply {
                put(body, w = 0, h = MATCH, weight = 1f)
                put(ScrollView(act).apply { isFillViewport = true; addView(controls, LayoutParams(MATCH, WRAP)) }, w = act.dp(260), h = MATCH)
            }
        } else {
            act.column().apply {
                put(body, w = MATCH, h = 0, weight = 1f)
                put(controls, w = MATCH)
            }
        }
}
