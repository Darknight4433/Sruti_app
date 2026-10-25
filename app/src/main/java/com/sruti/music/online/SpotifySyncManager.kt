package com.sruti.music.online

import android.content.Context
import android.util.Log
import com.sruti.music.data.db.PlaylistEntity
import com.sruti.music.data.db.SrutiDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * SpotifySyncManager handles recurring periodic synchronization (every 10 minutes)
 * for all imported Spotify playlists. It fetches updated tracklists from Spotify,
 * detects new songs added remotely, adds them to the user's playlist, matches their audio,
 * and re-attempts matching for any previously unresolved tracks.
 */
object SpotifySyncManager {

    private const val TAG = "SpotifySyncManager"

    // 10 minutes interval as requested
    const val SYNC_INTERVAL_MS = 10 * 60 * 1000L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var syncJob: Job? = null
    private val syncMutex = Mutex()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _activeSyncPlaylistId = MutableStateFlow<Long?>(null)
    val activeSyncPlaylistId: StateFlow<Long?> = _activeSyncPlaylistId.asStateFlow()

    private val _lastSyncResults = MutableStateFlow<Map<Long, SpotifySyncUpdateResult>>(emptyMap())
    val lastSyncResults: StateFlow<Map<Long, SpotifySyncUpdateResult>> = _lastSyncResults.asStateFlow()

    private val _lastSyncTime = MutableStateFlow(0L)
    val lastSyncTime: StateFlow<Long> = _lastSyncTime.asStateFlow()

    /**
     * Start the 10-minute periodic synchronization loop.
     * Safe to call multiple times (idempotent).
     */
    fun start(context: Context) {
        if (syncJob?.isActive == true) return

        val appContext = context.applicationContext
        syncJob = scope.launch {
            Log.d(TAG, "Starting SpotifySyncManager periodic background scheduler (every 10 minutes)")
            // Initial warm-up delay after app launch before first check
            delay(12_000L)

            while (isActive) {
                try {
                    syncAllPlaylists(appContext)
                } catch (e: Exception) {
                    Log.w(TAG, "Periodic sync iteration encountered error: ${e.message}")
                }
                delay(SYNC_INTERVAL_MS)
            }
        }
    }

    /**
     * Synchronize all imported Spotify playlists in the library.
     */
    suspend fun syncAllPlaylists(context: Context): List<SpotifySyncUpdateResult> = syncMutex.withLock {
        _isSyncing.value = true
        val database = SrutiDatabase.getDatabase(context)
        val importer = SpotifyPlaylistImporter(context)
        val results = mutableListOf<SpotifySyncUpdateResult>()

        try {
            val allPlaylists = database.musicDao().getAllPlaylistsSync()
            val spotifyPlaylists = mutableListOf<PlaylistEntity>()

            for (playlist in allPlaylists) {
                if (!playlist.spotifyId.isNullOrBlank()) {
                    spotifyPlaylists.add(playlist)
                } else {
                    // Check if playlist contains spotify songs (from legacy import)
                    val songs = database.musicDao().getSongsForPlaylistSync(playlist.id)
                    val detectedId = importer.detectSpotifyIdFromSongs(songs)
                    if (!detectedId.isNullOrBlank()) {
                        val updated = playlist.copy(
                            spotifyId = detectedId,
                            spotifyUrl = "https://open.spotify.com/playlist/$detectedId"
                        )
                        database.musicDao().updatePlaylistSpotifyInfo(
                            playlist.id,
                            detectedId,
                            "https://open.spotify.com/playlist/$detectedId",
                            playlist.lastSyncedAt
                        )
                        spotifyPlaylists.add(updated)
                    }
                }
            }

            Log.d(TAG, "Found ${spotifyPlaylists.size} Spotify playlists to sync")

            for (playlist in spotifyPlaylists) {
                _activeSyncPlaylistId.value = playlist.id
                val syncResult = importer.syncPlaylist(playlist)
                syncResult.onSuccess { res ->
                    results.add(res)
                    _lastSyncResults.value = _lastSyncResults.value + (playlist.id to res)
                    Log.d(TAG, "Synced playlist '${playlist.name}': ${res.newTracksCount} new songs, ${res.reMatchedCount} re-matched")
                }.onFailure { err ->
                    Log.w(TAG, "Failed syncing playlist '${playlist.name}': ${err.message}")
                }
            }

            _lastSyncTime.value = System.currentTimeMillis()
        } catch (e: Exception) {
            Log.e(TAG, "syncAllPlaylists error: ${e.message}", e)
        } finally {
            _activeSyncPlaylistId.value = null
            _isSyncing.value = false
        }

        return results
    }

    /**
     * Manually trigger immediate synchronization for a single playlist.
     */
    suspend fun syncPlaylistNow(context: Context, playlistId: Long): Result<SpotifySyncUpdateResult> = syncMutex.withLock {
        _isSyncing.value = true
        _activeSyncPlaylistId.value = playlistId
        val database = SrutiDatabase.getDatabase(context)
        val importer = SpotifyPlaylistImporter(context)

        return try {
            val playlist = database.musicDao().getPlaylistById(playlistId)
                ?: return Result.failure(IllegalArgumentException("Playlist not found"))

            val syncRes = importer.syncPlaylist(playlist)
            syncRes.onSuccess { res ->
                _lastSyncResults.value = _lastSyncResults.value + (playlist.id to res)
                _lastSyncTime.value = System.currentTimeMillis()
            }
            syncRes
        } catch (e: Exception) {
            Log.e(TAG, "syncPlaylistNow error on playlist $playlistId: ${e.message}", e)
            Result.failure(e)
        } finally {
            _activeSyncPlaylistId.value = null
            _isSyncing.value = false
        }
    }
}
