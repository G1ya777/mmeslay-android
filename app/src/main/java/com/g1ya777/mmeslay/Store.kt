package com.g1ya777.mmeslay

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File

data class Entry(
    val id: Long,
    val text: String,
    val createdAt: Long,
    val starred: Boolean,
    val mode: String,
    val fileName: String?,
    val durationMs: Long,
    val audio: String,
)

/** History and notes share one table: a note is an entry with a star, and is never pruned. */
class Store(ctx: Context, private val audioDir: File) : SQLiteOpenHelper(ctx, "transcripts.db", null, 1) {
    /** Told about every entry that disappears, so that open sessions let go of it. */
    var onRemoved: (Long) -> Unit = {}

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE entry (
            id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at INTEGER NOT NULL,
            history_at INTEGER NOT NULL, starred INTEGER NOT NULL DEFAULT 0, mode TEXT NOT NULL,
            file_name TEXT, duration_ms INTEGER NOT NULL, audio TEXT NOT NULL)""",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun list(starred: Boolean): List<Entry> = query("starred = ?", if (starred) "1" else "0")

    fun get(id: Long): Entry? = query("id = ?", id.toString()).firstOrNull()

    fun insert(text: String, mode: Mode, fileName: String?, durationMs: Long, audio: String): Long {
        val now = System.currentTimeMillis()
        val v = ContentValues()
        v.put("text", text)
        v.put("created_at", now)
        v.put("history_at", now)
        v.put("mode", mode.name)
        v.put("file_name", fileName)
        v.put("duration_ms", durationMs)
        v.put("audio", audio)
        return writableDatabase.insertOrThrow("entry", null, v)
    }

    fun update(id: Long, text: String, durationMs: Long) {
        val v = ContentValues()
        v.put("text", text)
        v.put("duration_ms", durationMs)
        writableDatabase.update("entry", v, "id = ?", arrayOf(id.toString()))
    }

    /** Taking the star away puts the entry at the top of the history, so it is not pruned at once. */
    fun setStarred(id: Long, starred: Boolean) {
        val v = ContentValues()
        v.put("starred", if (starred) 1 else 0)
        v.put("history_at", System.currentTimeMillis())
        writableDatabase.update("entry", v, "id = ?", arrayOf(id.toString()))
    }

    fun delete(id: Long) {
        val entry = get(id) ?: return
        writableDatabase.delete("entry", "id = ?", arrayOf(id.toString()))
        audioFile(entry).delete()
        onRemoved(id)
    }

    fun prune(keep: Int, except: Long) =
        list(starred = false).drop(keep).filter { it.id != except }.forEach { delete(it.id) }

    fun audioFile(entry: Entry) = File(audioDir, entry.audio)

    /** Removes recordings that no entry points to, for example after a crash before any text. */
    fun removeOrphans() {
        val known = query("1 = ?", "1").map { it.audio }.toSet()
        audioDir.listFiles()?.filter { it.name !in known }?.forEach { it.delete() }
    }

    private fun query(where: String, arg: String): List<Entry> =
        readableDatabase.query("entry", null, where, arrayOf(arg), null, null, "history_at DESC, id DESC").use { c ->
            generateSequence { if (c.moveToNext()) read(c) else null }.toList()
        }

    private fun read(c: Cursor) = Entry(
        id = c.getLong(c.getColumnIndexOrThrow("id")),
        text = c.getString(c.getColumnIndexOrThrow("text")),
        createdAt = c.getLong(c.getColumnIndexOrThrow("created_at")),
        starred = c.getInt(c.getColumnIndexOrThrow("starred")) == 1,
        mode = c.getString(c.getColumnIndexOrThrow("mode")),
        fileName = c.getString(c.getColumnIndexOrThrow("file_name")),
        durationMs = c.getLong(c.getColumnIndexOrThrow("duration_ms")),
        audio = c.getString(c.getColumnIndexOrThrow("audio")),
    )
}
