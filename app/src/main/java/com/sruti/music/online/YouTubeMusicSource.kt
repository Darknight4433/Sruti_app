package com.sruti.music.online

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class YouTubeMusicSource : MusicSource {

    override val sourceId: String = "youtube"
    override val displayName: String = "YouTube Music"
    override val permitsDownload: Boolean = true

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    companion object {
        private const val TAG = "YouTubeMusicSource"

        // Redundant public Invidious and Piped instances for high availability
        private val INVIDIOUS_INSTANCES = listOf(
            "https://inv.nadeko.net",
            "https://invidious.nerdvpn.de",
            "https://invidious.private.coffee",
            "https://yt.artemislena.eu"
        )

        private val PIPED_INSTANCES = listOf(
            "https://pipedapi.kavin.rocks",
            "https://api.piped.privacydev.net",
            "https://pipedapi.tokhmi.xyz"
        )
    }

    override suspend fun search(query: String): Result<List<OnlineTrack>> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return@withContext Result.success(emptyList())
        }

        // Try Invidious first
        val invidiousResult = searchInvidious(trimmed)
        if (invidiousResult.isNotEmpty()) {
            return@withContext Result.success(invidiousResult)
        }

        // Fallback to Piped
        val pipedResult = searchPiped(trimmed)
        if (pipedResult.isNotEmpty()) {
            return@withContext Result.success(pipedResult)
        }

        Result.success(emptyList())
    }

    private fun searchInvidious(query: String): List<OnlineTrack> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        for (base in INVIDIOUS_INSTANCES) {
            try {
                val url = "$base/api/v1/search?q=$encoded&type=video"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()

                val response = httpClient.newCall(request).execute()
                if (!response.isSuccessful) continue

                val body = response.body?.string() ?: continue
                val array = JSONArray(body)
                val tracks = mutableListOf<OnlineTrack>()

                for (i in 0 until minOf(array.length(), 20)) {
                    val item = array.optJSONObject(i) ?: continue
                    val videoId = item.optString("videoId")
                    if (videoId.isBlank()) continue

                    val rawTitle = item.optString("title", "Unknown Track")
                    val author = item.optString("author", "YouTube")
                    val lengthSeconds = item.optInt("lengthSeconds", 0)

                    val artworkUrl = "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                    // Direct Invidious audio stream URL (itag 140 = 128kbps AAC M4A)
                    val streamUrl = "$base/latest_version?id=$videoId&itag=140"

                    tracks.add(
                        OnlineTrack(
                            id = "yt_$videoId",
                            title = cleanYouTubeTitle(rawTitle),
                            artist = author,
                            album = "YouTube",
                            durationSeconds = lengthSeconds,
                            artworkUrl = artworkUrl,
                            streamUrl = streamUrl,
                            downloadUrl = streamUrl,
                            sourceId = sourceId,
                            permitsDownload = true
                        )
                    )
                }

                if (tracks.isNotEmpty()) {
                    Log.d(TAG, "Invidious search matched ${tracks.size} tracks from $base")
                    return tracks
                }
            } catch (e: Exception) {
                Log.w(TAG, "Invidious instance $base failed: ${e.message}")
            }
        }
        return emptyList()
    }

    private fun searchPiped(query: String): List<OnlineTrack> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        for (base in PIPED_INSTANCES) {
            try {
                val url = "$base/search?q=$encoded&filter=music_songs"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .build()

                val response = httpClient.newCall(request).execute()
                if (!response.isSuccessful) continue

                val body = response.body?.string() ?: continue
                val root = JSONObject(body)
                val items = root.optJSONArray("items") ?: continue
                val tracks = mutableListOf<OnlineTrack>()

                for (i in 0 until minOf(items.length(), 20)) {
                    val item = items.optJSONObject(i) ?: continue
                    val urlStr = item.optString("url")
                    val videoId = if (urlStr.contains("v=")) {
                        urlStr.substringAfter("v=").substringBefore("&")
                    } else if (urlStr.startsWith("/watch?v=")) {
                        urlStr.removePrefix("/watch?v=")
                    } else ""
                    if (videoId.isBlank()) continue

                    val rawTitle = item.optString("title", "Unknown Track")
                    val author = item.optString("uploaderName", "YouTube")
                    val duration = item.optInt("duration", 0)
                    val thumbnail = item.optString("thumbnail").ifBlank {
                        "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"
                    }

                    val streamUrl = "https://inv.nadeko.net/latest_version?id=$videoId&itag=140"

                    tracks.add(
                        OnlineTrack(
                            id = "yt_$videoId",
                            title = cleanYouTubeTitle(rawTitle),
                            artist = author,
                            album = "YouTube",
                            durationSeconds = duration,
                            artworkUrl = thumbnail,
                            streamUrl = streamUrl,
                            downloadUrl = streamUrl,
                            sourceId = sourceId,
                            permitsDownload = true
                        )
                    )
                }

                if (tracks.isNotEmpty()) {
                    Log.d(TAG, "Piped search matched ${tracks.size} tracks from $base")
                    return tracks
                }
            } catch (e: Exception) {
                Log.w(TAG, "Piped instance $base failed: ${e.message}")
            }
        }
        return emptyList()
    }

    override suspend fun resolveStream(track: OnlineTrack): Result<String> = withContext(Dispatchers.IO) {
        val videoId = track.id.removePrefix("yt_")
        if (videoId.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Invalid YouTube video ID"))
        }

        // Try direct Invidious audio extraction
        for (base in INVIDIOUS_INSTANCES) {
            try {
                val directUrl = "$base/latest_version?id=$videoId&itag=140"
                val headReq = Request.Builder().url(directUrl).head().build()
                val resp = httpClient.newCall(headReq).execute()
                if (resp.isSuccessful || resp.isRedirect) {
                    return@withContext Result.success(directUrl)
                }
            } catch (e: Exception) {
                // try next
            }
        }

        // Fallback to existing streamUrl
        if (!track.streamUrl.isNullOrBlank()) {
            return@withContext Result.success(track.streamUrl)
        }

        Result.failure(IllegalStateException("Failed to resolve stream for YouTube track ${track.title}"))
    }

    private fun cleanYouTubeTitle(title: String): String {
        return title
            .replace(Regex("(?i)\\[(Official Video|Official Audio|Music Video|Lyrics|Audio|MV)\\]"), "")
            .replace(Regex("(?i)\\((Official Video|Official Audio|Music Video|Lyrics|Audio|MV)\\)"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}

