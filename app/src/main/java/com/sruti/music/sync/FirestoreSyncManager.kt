package com.sruti.music.sync

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.sruti.music.data.db.FavoriteEntity
import com.sruti.music.data.db.PlaylistEntity
import com.sruti.music.data.db.PlaylistSongEntity
import com.sruti.music.data.db.SrutiDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object FirestoreSyncManager {

    private const val TAG = "FirestoreSyncManager"
    private const val AUTO_BACKUP_INTERVAL_MS = 15 * 60 * 1000L // every 15 minutes

    private val firestore by lazy { FirebaseFirestore.getInstance() }
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private var autoBackupJob: Job? = null
    private var debouncedBackupJob: Job? = null
    private val backupMutex = Mutex()

    /**
     * Start automatic periodic cloud backup for the signed-in Google/Firebase user.
     * Backs up every 15 minutes in the background automatically.
     */
    fun start(context: Context) {
        if (autoBackupJob?.isActive == true) return

        val appContext = context.applicationContext
        autoBackupJob = scope.launch {
            Log.d(TAG, "Starting FirestoreSyncManager automatic backup service (every 15 min)")
            // Warm-up delay after app launch
            delay(15_000L)

            while (isActive) {
                try {
                    val uid = getCurrentUserId(appContext)
                    if (!uid.isNullOrBlank()) {
                        Log.d(TAG, "Running periodic automatic backup to Firestore for user: $uid")
                        backupAll(appContext)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Periodic auto-backup exception: ${e.message}")
                }
                delay(AUTO_BACKUP_INTERVAL_MS)
            }
        }
    }

    /**
     * Debounced backup (called when playlists, songs or favorites are modified)
     */
    fun triggerDebouncedBackup(context: Context) {
        val appContext = context.applicationContext
        debouncedBackupJob?.cancel()
        debouncedBackupJob = scope.launch {
            delay(6_000L)
            val uid = getCurrentUserId(appContext)
            if (!uid.isNullOrBlank()) {
                Log.d(TAG, "Triggering debounced cloud backup for user: $uid")
                backupAll(appContext)
            }
        }
    }

    fun getCurrentUserId(context: Context): String? {
        val prefs = context.getSharedPreferences("sruti_auth_prefs", Context.MODE_PRIVATE)
        val savedUid = prefs.getString("user_uid", null)
        val isAuth = prefs.getBoolean("is_authenticated", false)
        if (isAuth && !savedUid.isNullOrBlank()) {
            return savedUid
        }

        val fbUser = auth.currentUser
        if (fbUser != null && !fbUser.isAnonymous) {
            return fbUser.uid
        }

        return savedUid ?: fbUser?.uid
    }

    suspend fun resolveUserId(context: Context): String? {
        val prefs = context.getSharedPreferences("sruti_auth_prefs", Context.MODE_PRIVATE)
        val savedUid = prefs.getString("user_uid", null)
        val isAuth = prefs.getBoolean("is_authenticated", false)
        if (isAuth && !savedUid.isNullOrBlank()) {
            return savedUid
        }

        ensureFirebaseAuthToken()
        val fbUser = auth.currentUser
        return fbUser?.uid ?: savedUid
    }

    /**
     * Back up a single playlist and its tracks to Firestore under users/{userId}/playlists/{docKey}
     */
    fun backupPlaylistAsync(context: Context, playlistId: Long) {
        val appContext = context.applicationContext
        scope.launch {
            backupPlaylist(appContext, playlistId)
        }
    }

    fun deletePlaylistAsync(context: Context, playlistId: Long, spotifyId: String? = null) {
        val appContext = context.applicationContext
        scope.launch {
            deletePlaylist(appContext, playlistId, spotifyId)
        }
    }

    suspend fun deletePlaylist(context: Context, playlistId: Long, spotifyId: String? = null) = withContext(Dispatchers.IO) {
        try {
            ensureFirebaseAuthToken()
            val userId = getCurrentUserId(context) ?: resolveUserId(context) ?: return@withContext
            val docKey = if (!spotifyId.isNullOrBlank()) "spotify_$spotifyId" else "pl_$playlistId"
            firestore.collection("users")
                .document(userId)
                .collection("playlists")
                .document(docKey)
                .delete()
                .await()
            Log.d(TAG, "Deleted playlist document '$docKey' from Firestore")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete playlist from Firestore: ${e.message}")
        }
    }

    private suspend fun ensureFirebaseAuthTokenOrThrow() {
        if (auth.currentUser == null) {
            withTimeoutOrNull(12_000L) {
                auth.signInAnonymously().await()
            } ?: throw IllegalStateException("Firebase Auth timed out — check internet & enable Anonymous Auth in Firebase Console")
            Log.d(TAG, "Initialized anonymous token for Firestore access")
        }
    }

    private suspend fun ensureFirebaseAuthToken() {
        if (auth.currentUser == null) {
            runCatching {
                withTimeoutOrNull(12_000L) {
                    auth.signInAnonymously().await()
                }
                Log.d(TAG, "Initialized anonymous token for Firestore access")
            }.onFailure { e ->
                Log.e(TAG, "Anonymous sign-in failed (check Firebase Auth > Anonymous enabled): ${e.message}")
            }
        }
    }

    suspend fun backupPlaylist(context: Context, playlistId: Long) = withContext(Dispatchers.IO) {
        try {
            backupPlaylistOrThrow(context, playlistId)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to backup playlist to Firestore: ${e.message}", e)
        }
    }

    private suspend fun backupPlaylistOrThrow(context: Context, playlistId: Long): Boolean = withContext(Dispatchers.IO) {
        val database = SrutiDatabase.getDatabase(context)
        ensureFirebaseAuthTokenOrThrow()
        val userId = getCurrentUserId(context) ?: resolveUserId(context)
            ?: throw IllegalStateException("No user ID available for backup")
        val playlist = database.musicDao().getPlaylistById(playlistId) ?: return@withContext false
        if (playlist.id == -999L) return@withContext false // Do not backup virtual downloads playlist

        val songs = database.musicDao().getSongsForPlaylistSync(playlistId)
        // Firestore single document limit is 1 MiB; cap embedded song array to keep document well under 1 MiB
        val songsForDoc = songs.take(400)

        val songMaps = songsForDoc.map { song ->
            mapOf(
                "trackId" to song.trackId,
                "title" to song.title,
                "artist" to song.artist,
                "album" to song.album,
                "durationSeconds" to song.durationSeconds,
                "artworkUriString" to (song.artworkUriString ?: ""),
                "sourceId" to song.sourceId,
                "mediaUriString" to (song.mediaUriString ?: ""),
                "sortOrder" to song.sortOrder,
                "addedAt" to song.addedAt
            )
        }

        val docData = hashMapOf(
            "playlistId" to playlist.id,
            "name" to playlist.name,
            "artworkUrl" to (playlist.artworkUrl ?: ""),
            "artworkUri" to (playlist.artworkUri ?: ""),
            "createdAt" to playlist.createdAt,
            "spotifyId" to (playlist.spotifyId ?: ""),
            "spotifyUrl" to (playlist.spotifyUrl ?: ""),
            "isSpotify" to (!playlist.spotifyId.isNullOrBlank() || songs.any { it.trackId.startsWith("spotify_") }),
            "trackCount" to songs.size,
            "songs" to songMaps,
            "updatedAt" to System.currentTimeMillis()
        )

        // Stable cloud document key
        val docKey = if (!playlist.spotifyId.isNullOrBlank()) "spotify_${playlist.spotifyId}" else "pl_${playlist.id}"

        withTimeoutOrNull(15_000L) {
            firestore.collection("users")
                .document(userId)
                .collection("playlists")
                .document(docKey)
                .set(docData, SetOptions.merge())
                .await()
        } ?: throw IllegalStateException("Firestore write timed out for '${playlist.name}' — check internet or Firestore Rules")

        Log.d(TAG, "Successfully backed up playlist '${playlist.name}' ($docKey) with ${songs.size} tracks to Firestore")
        true
    }

    /**
     * Back up all user playlists and favorites to Cloud Firestore
     */
    fun backupAllAsync(context: Context) {
        val appContext = context.applicationContext
        scope.launch {
            backupAll(appContext)
        }
    }

    suspend fun backupAll(context: Context) {
        backupAllWithResult(context)
    }

    suspend fun backupAllWithResult(context: Context): Result<String> = withContext(Dispatchers.IO) {
        val database = SrutiDatabase.getDatabase(context)

        val locked = backupMutex.tryLock()
        if (!locked) {
            return@withContext Result.failure(IllegalStateException("A backup is already in progress. Try again in a moment."))
        }
        try {
            ensureFirebaseAuthTokenOrThrow()
            val userId = getCurrentUserId(context) ?: resolveUserId(context)
                ?: return@withContext Result.failure(IllegalStateException("No user ID available"))
            val allPlaylists = database.musicDao().getAllPlaylistsSync()
            var playlistCount = 0
            var firstError: Throwable? = null
            for (pl in allPlaylists) {
                if (pl.id != -999L) {
                    runCatching {
                        if (backupPlaylistOrThrow(context, pl.id)) {
                            playlistCount++
                        }
                    }.onFailure { err ->
                        Log.e(TAG, "Playlist '${pl.name}' backup failed: ${err.message}", err)
                        if (firstError == null) firstError = err
                    }
                }
            }

            // Also backup favorites (even if empty so removals sync)
            val favorites = database.musicDao().getAllFavoritesSync()
            val favMaps = favorites.map { fav ->
                mapOf(
                    "trackId" to fav.trackId,
                    "title" to fav.title,
                    "artist" to fav.artist,
                    "album" to fav.album,
                    "durationSeconds" to fav.durationSeconds,
                    "mediaUriString" to (fav.mediaUriString ?: ""),
                    "artworkUriString" to (fav.artworkUriString ?: ""),
                    "isLocal" to fav.isLocal,
                    "addedAt" to fav.addedAt
                )
            }

            val favData = hashMapOf(
                "items" to favMaps,
                "updatedAt" to System.currentTimeMillis()
            )

            withTimeoutOrNull(15_000L) {
                firestore.collection("users")
                    .document(userId)
                    .collection("data")
                    .document("favorites")
                    .set(favData, SetOptions.merge())
                    .await()
            } ?: throw IllegalStateException("Firestore write timed out for favorites — check internet or Firestore Rules")

            val msg = if (firstError != null && playlistCount == 0 && allPlaylists.any { it.id != -999L }) {
                return@withContext Result.failure(firstError!!)
            } else {
                "Backed up $playlistCount playlists & ${favorites.size} favorites!"
            }
            Log.d(TAG, msg)
            Result.success(msg)
        } catch (e: Exception) {
            Log.e(TAG, "Failed backupAll to Firestore: ${e.message}", e)
            Result.failure(e)
        } finally {
            backupMutex.unlock()
        }
    }

    /**
     * Restore user's playlists and favorites from Cloud Firestore (e.g. after reinstalling app or signing in)
     */
    fun restoreUserDataAsync(context: Context, onComplete: ((restoredCount: Int) -> Unit)? = null) {
        val appContext = context.applicationContext
        scope.launch {
            val count = restoreUserData(appContext)
            withContext(Dispatchers.Main) {
                onComplete?.invoke(count)
            }
        }
    }

    suspend fun restoreUserData(context: Context): Int = withContext(Dispatchers.IO) {
        val userId = getCurrentUserId(context) ?: return@withContext 0
        val database = SrutiDatabase.getDatabase(context)
        var restoredPlaylistsCount = 0

        try {
            ensureFirebaseAuthToken()
            Log.d(TAG, "Checking Firestore cloud backup for user: $userId")
            val snapshot = firestore.collection("users")
                .document(userId)
                .collection("playlists")
                .get()
                .await()

            val existingPlaylists = database.musicDao().getAllPlaylistsSync()
            val existingNames = existingPlaylists.map { it.name.lowercase().trim() }.toSet()
            val existingSpotifyIds = existingPlaylists.mapNotNull { it.spotifyId }.toSet()

            for (doc in snapshot.documents) {
                val name = doc.getString("name") ?: continue
                val spotifyId = doc.getString("spotifyId")
                val spotifyUrl = doc.getString("spotifyUrl")
                val artworkUrl = doc.getString("artworkUrl")
                val artworkUri = doc.getString("artworkUri")
                val createdAt = doc.getLong("createdAt") ?: System.currentTimeMillis()

                // Prevent duplicating if already exists locally
                val alreadyExists = (spotifyId != null && spotifyId in existingSpotifyIds) || (name.lowercase().trim() in existingNames)
                if (alreadyExists) {
                    continue
                }

                val newPlaylistId = database.musicDao().insertPlaylist(
                    PlaylistEntity(
                        name = name,
                        artworkUrl = artworkUrl?.ifBlank { null },
                        artworkUri = artworkUri?.ifBlank { null },
                        createdAt = createdAt,
                        spotifyId = spotifyId?.ifBlank { null },
                        spotifyUrl = spotifyUrl?.ifBlank { null },
                        lastSyncedAt = System.currentTimeMillis()
                    )
                )

                // Restore tracks
                val rawSongs = doc.get("songs")
                val songsList = (rawSongs as? List<*>)?.filterIsInstance<Map<String, Any>>()
                if (!songsList.isNullOrEmpty()) {
                    val entities = songsList.mapIndexed { idx, s ->
                        PlaylistSongEntity(
                            playlistId = newPlaylistId,
                            trackId = s["trackId"] as? String ?: "restored_${newPlaylistId}_$idx",
                            title = s["title"] as? String ?: "Unknown Track",
                            artist = s["artist"] as? String ?: "Unknown Artist",
                            album = s["album"] as? String ?: "",
                            durationSeconds = (s["durationSeconds"] as? Number)?.toInt() ?: 0,
                            mediaUriString = (s["mediaUriString"] as? String)?.ifBlank { null },
                            artworkUriString = (s["artworkUriString"] as? String)?.ifBlank { null } ?: artworkUrl,
                            artworkResId = com.sruti.music.R.drawable.sruti_artwork_fallback,
                            sourceId = s["sourceId"] as? String ?: "",
                            sortOrder = (s["sortOrder"] as? Number)?.toInt() ?: idx,
                            addedAt = (s["addedAt"] as? Number)?.toLong() ?: System.currentTimeMillis()
                        )
                    }
                    database.musicDao().insertPlaylistSongs(entities)
                }

                restoredPlaylistsCount++
                Log.d(TAG, "Restored playlist '$name' with ${songsList?.size ?: 0} tracks from Firestore")
            }

            // Restore favorites
            val favDoc = firestore.collection("users")
                .document(userId)
                .collection("data")
                .document("favorites")
                .get()
                .await()

            val rawFavs = favDoc.get("items")
            val favList = (rawFavs as? List<*>)?.filterIsInstance<Map<String, Any>>()
            if (!favList.isNullOrEmpty()) {
                val favEntities = favList.mapNotNull { f ->
                    val tId = f["trackId"] as? String ?: return@mapNotNull null
                    FavoriteEntity(
                        trackId = tId,
                        title = f["title"] as? String ?: "Unknown",
                        artist = f["artist"] as? String ?: "Unknown",
                        album = f["album"] as? String ?: "",
                        durationSeconds = (f["durationSeconds"] as? Number)?.toInt() ?: 0,
                        mediaUriString = (f["mediaUriString"] as? String)?.ifBlank { null },
                        artworkUriString = (f["artworkUriString"] as? String)?.ifBlank { null },
                        isLocal = f["isLocal"] as? Boolean ?: false,
                        addedAt = (f["addedAt"] as? Number)?.toLong() ?: System.currentTimeMillis()
                    )
                }
                database.musicDao().insertFavorites(favEntities)
                Log.d(TAG, "Restored ${favEntities.size} favorites from Firestore")
            }

        } catch (e: Exception) {
            Log.w(TAG, "Error restoring user data from Firestore: ${e.message}")
        }

        return@withContext restoredPlaylistsCount
    }
}

