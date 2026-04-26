package com.torrentbox.personal.data

import android.content.Context
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Persists the user's exposed FolderSources list in DataStore as a JSON blob,
 * and seeds sensible defaults on first launch (Photos, Videos, Audio, Downloads).
 */
object FolderSourceStore {

    /** Load persisted list, seeding defaults the first time. */
    suspend fun load(context: Context): List<FolderSource> {
        val json = AppPrefs.folderSourcesJson(context).first()
        if (json.isNullOrBlank()) {
            val initialised = AppPrefs.foldersInitialized(context).first()
            if (!initialised) {
                val defaults = defaultMediaSources()
                save(context, defaults)
                AppPrefs.setFoldersInitialized(context)
                return defaults
            }
            return emptyList()
        }
        return parseOrEmpty(json)
    }

    suspend fun save(context: Context, sources: List<FolderSource>) {
        AppPrefs.setFolderSourcesJson(context, toJson(sources))
    }

    fun defaultMediaSources(): List<FolderSource> = listOf(
        FolderSource.Media(
            id = "photos",
            name = "Photos",
            emoji = "📸",
            kind = FolderSource.MediaKind.PHOTOS
        ),
        FolderSource.Media(
            id = "videos",
            name = "Videos",
            emoji = "🎬",
            kind = FolderSource.MediaKind.VIDEOS
        ),
        FolderSource.Media(
            id = "audio",
            name = "Audio",
            emoji = "🎵",
            kind = FolderSource.MediaKind.AUDIO
        ),
        FolderSource.Media(
            id = "downloads",
            name = "Downloads",
            emoji = "📥",
            kind = FolderSource.MediaKind.DOWNLOADS
        )
    )

    fun makeSafSource(treeUri: String, displayName: String): FolderSource.Saf =
        FolderSource.Saf(
            id = "saf_" + UUID.randomUUID().toString().take(8),
            name = displayName.ifBlank { "Folder" },
            emoji = "📁",
            treeUri = treeUri
        )

    // ---- JSON helpers ----

    fun toJson(sources: List<FolderSource>): String {
        val arr = JSONArray()
        for (s in sources) {
            val o = JSONObject()
            o.put("id", s.id)
            o.put("name", s.name)
            o.put("emoji", s.emoji)
            o.put("enabled", s.enabled)
            when (s) {
                is FolderSource.Media -> {
                    o.put("type", "media")
                    o.put("kind", s.kind.name)
                }
                is FolderSource.Saf -> {
                    o.put("type", "saf")
                    o.put("treeUri", s.treeUri)
                }
            }
            arr.put(o)
        }
        return arr.toString()
    }

    fun parseOrEmpty(json: String): List<FolderSource> {
        return try {
            val arr = JSONArray(json)
            val out = ArrayList<FolderSource>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val type = o.optString("type")
                val enabled = o.optBoolean("enabled", true)
                val id = o.optString("id")
                val name = o.optString("name", "Folder")
                val emoji = o.optString("emoji", "📁")
                when (type) {
                    "media" -> {
                        val kind = runCatching {
                            FolderSource.MediaKind.valueOf(o.optString("kind"))
                        }.getOrNull() ?: continue
                        out += FolderSource.Media(
                            id = id,
                            name = name,
                            emoji = emoji,
                            kind = kind,
                            enabled = enabled
                        )
                    }
                    "saf" -> {
                        val tree = o.optString("treeUri")
                        if (tree.isNotBlank()) {
                            out += FolderSource.Saf(
                                id = id,
                                name = name,
                                emoji = emoji,
                                treeUri = tree,
                                enabled = enabled
                            )
                        }
                    }
                }
            }
            out
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
