package com.multiout.live

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.util.UUID

object AudioInfo {
    class Info(val channels: Int, val durationMs: Long)
    fun probe(ctx: Context, uri: Uri): Info? {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    val d = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
                    return Info(f.getInteger(MediaFormat.KEY_CHANNEL_COUNT), d)
                }
            }
            return null
        } catch (e: Exception) { return null } finally { ex.release() }
    }
}

object SongImporter {
    private val exts = setOf("wav", "mp3", "flac", "ogg", "m4a", "aac", "opus")

    private fun isAudio(f: DocumentFile): Boolean =
        f.isFile && (f.type?.startsWith("audio/") == true ||
            f.name?.substringAfterLast('.', "")?.lowercase() in exts)

    private fun build(ctx: Context, dir: DocumentFile): Song? {
        val files = dir.listFiles().filter { isAudio(it) }.sortedBy { it.name?.lowercase() }
        if (files.isEmpty()) return null
        val infos = files.map { it to AudioInfo.probe(ctx, it.uri) }.filter { it.second != null }
        val stereo = infos.firstOrNull { it.second!!.channels >= 2 }?.first
        val monos = infos.filter { it.second!!.channels == 1 }.map { it.first }
        return Song(UUID.randomUUID().toString(), dir.name ?: "Canción",
            stereo?.uri?.toString(), monos.getOrNull(0)?.uri?.toString(), monos.getOrNull(1)?.uri?.toString())
    }

    /** Si la carpeta tiene audios, es una canción; además, cada subcarpeta con audios es otra canción. */
    fun importTree(ctx: Context, tree: Uri): List<Song> {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: return emptyList()
        val out = mutableListOf<Song>()
        build(ctx, root)?.let { out += it }
        root.listFiles().filter { it.isDirectory }.sortedBy { it.name?.lowercase() }
            .forEach { d -> build(ctx, d)?.let { out += it } }
        return out
    }
}
