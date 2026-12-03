package com.example.retroWalkman

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

data class Song(
    val id: Long,
    val title: String,
    val artist: String,
    val folder: String,
    val durationMs: Long
) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

fun formatTime(ms: Long): String {
    val s = ms / 1000
    return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
}

object MusicScanner {
    private val extensions = setOf("mp3", "flac", "wav", "m4a")

    /** Blocking query; call off the main thread. */
    @Suppress("DEPRECATION")
    fun scan(context: Context): List<Song> {
        val columns = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DATA, MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.IS_RINGTONE} = 0 AND " +
            "${MediaStore.Audio.Media.IS_NOTIFICATION} = 0 AND ${MediaStore.Audio.Media.IS_ALARM} = 0"
        val songs = mutableListOf<Song>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, columns, selection, null,
            "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(3) ?: continue
                val file = File(path)
                if (file.extension.lowercase(Locale.US) !in extensions) continue
                val artist = c.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING } ?: "Unknown Artist"
                songs += Song(
                    c.getLong(0), c.getString(1) ?: file.nameWithoutExtension, artist,
                    file.parent ?: "/", c.getLong(4)
                )
            }
        }
        return songs
    }
}

/** Playlists persisted as JSON: { name: [songId, ...] }. */
class PlaylistStore(context: Context) {
    private val prefs = context.getSharedPreferences("playlists", Context.MODE_PRIVATE)
    private val json = runCatching { JSONObject(prefs.getString("data", "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun names(): List<String> = json.keys().asSequence().toList().sortedBy { it.lowercase() }

    fun ids(name: String): List<Long> {
        val array = json.optJSONArray(name) ?: return emptyList()
        return List(array.length()) { array.getLong(it) }
    }

    fun create(name: String): Boolean {
        if (name.isBlank() || json.has(name)) return false
        put(name, emptyList())
        return true
    }

    fun delete(name: String) {
        json.remove(name)
        save()
    }

    fun add(name: String, id: Long) {
        if (id !in ids(name)) put(name, ids(name) + id)
    }

    fun remove(name: String, id: Long) = put(name, ids(name) - id)

    private fun put(name: String, ids: List<Long>) {
        json.put(name, JSONArray(ids))
        save()
    }

    private fun save() = prefs.edit().putString("data", json.toString()).apply()
}
