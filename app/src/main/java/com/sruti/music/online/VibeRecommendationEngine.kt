package com.sruti.music.online

import android.util.Log
import com.sruti.music.data.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Fetches real, playable vibe-matching tracks based on a seed song's artist,
 * mood/style keywords, and title so playback continues seamlessly in the same vibe.
 */
object VibeRecommendationEngine {

    private const val TAG = "VibeRecommendationEngine"

    private val VIBE_KEYWORDS = listOf(
        "lofi", "lo-fi", "chill", "sad", "acoustic", "unplugged",
        "slowed", "reverb", "remix", "mashup", "phonk", "synthwave",
        "bhajan", "devotional", "mantra", "aarti", "classical",
        "anime", "ost", "jpop", "kpop", "rock", "jazz", "hip hop",
        "rap", "party", "dance", "romantic", "love", "ambient", "instrumental"
    )

    suspend fun fetchVibeTracks(
        seedTrack: Track,
        excludeTrackIds: Set<String> = emptySet(),
        excludeTitles: Set<String> = emptySet(),
        limit: Int = 8
    ): List<Track> = withContext(Dispatchers.IO) {
        val cleanArtist = seedTrack.artist
            .replace(Regex("(?i)(feat\\.?|ft\\.?|&|,).*"), "")
            .trim()
        val cleanTitle = TrackMatchingEngine.cleanTitle(seedTrack.title)
        val combinedText = "${seedTrack.title} ${seedTrack.album} ${seedTrack.artist}".lowercase()
        val matchedVibe = VIBE_KEYWORDS.firstOrNull { combinedText.contains(it) }

        val queries = buildList {
            if (cleanArtist.isNotBlank() && !cleanArtist.equals("Unknown Artist", ignoreCase = true)) {
                if (matchedVibe != null) {
                    add("$cleanArtist $matchedVibe")
                }
                add("$cleanArtist songs")
            }
            if (matchedVibe != null) {
                add("$matchedVibe music mix")
            } else if (cleanTitle.isNotBlank()) {
                add("$cleanTitle similar songs")
            }
        }.distinct()

        if (queries.isEmpty()) return@withContext emptyList()

        val seenKeys = mutableSetOf<String>()
        seenKeys.add("${seedTrack.title.lowercase().trim()}_${seedTrack.artist.lowercase().trim()}")
        excludeTitles.forEach { seenKeys.add(it.lowercase().trim()) }

        val recommendations = mutableListOf<Track>()

        for (query in queries) {
            if (recommendations.size >= limit) break
            try {
                val results = MusicSourceRegistry.searchAllSources(query)
                for (onlineTrack in results) {
                    if (recommendations.size >= limit) break
                    if (onlineTrack.streamUrl.isNullOrBlank()) continue
                    if (onlineTrack.id in excludeTrackIds || onlineTrack.id == seedTrack.id) continue

                    val titleKey = onlineTrack.title.lowercase().trim()
                    val pairKey = "${titleKey}_${onlineTrack.artist.lowercase().trim()}"
                    if (titleKey in seenKeys || pairKey in seenKeys) continue

                    seenKeys.add(titleKey)
                    seenKeys.add(pairKey)
                    recommendations.add(
                        onlineTrack.toTrack().copy(isRecommended = true)
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Vibe search failed for '$query': ${e.message}")
            }
        }

        Log.d(TAG, "Fetched ${recommendations.size} vibe tracks for '${seedTrack.title}' by '${seedTrack.artist}'")
        recommendations
    }
}
