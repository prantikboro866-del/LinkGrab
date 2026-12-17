package com.example.data

import com.example.model.DownloadJob
import com.example.model.DownloadStatus
import com.example.model.MediaFormat
import com.example.model.MediaQuality
import com.example.model.UserProfile
import com.example.model.UserSettings
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class LinkGrabRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
) {

  companion object {
    const val HOURLY_DOWNLOAD_LIMIT = 10L
    private const val ONE_HOUR_MS = 3600_000L
  }

  private fun requireUserId(): String =
    auth.currentUser?.uid
      ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

  fun observeUserProfile(userId: String): Flow<UserProfile?> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Signed-in user mismatch." }
    val path = "users/$uid"
    emitAll(
      db.collection("users")
        .document(uid)
        .snapshots()
        .map { snapshot ->
          if (!snapshot.exists()) null
          else snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<com.google.firebase.firestore.FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, path)
          }
          throw error
        }
    )
  }

  fun observeDownloads(userId: String): Flow<List<DownloadJob>> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Signed-in user mismatch." }
    val path = "users/$uid/downloads"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("downloads")
        .orderBy("createdAt", Query.Direction.DESCENDING)
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(DownloadJob::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<com.google.firebase.firestore.FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  fun observeDownloadJob(userId: String, jobId: String): Flow<DownloadJob?> = flow {
    val uid = requireUserId()
    check(uid == userId) { "Signed-in user mismatch." }
    val path = "users/$uid/downloads/$jobId"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("downloads")
        .document(jobId)
        .snapshots()
        .map { snapshot ->
          if (!snapshot.exists()) null
          else snapshot.toObject(DownloadJob::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<com.google.firebase.firestore.FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, path)
          }
          throw error
        }
    )
  }

  suspend fun ensureUserProfile(user: FirebaseUser, initialThemeMode: String): Result<Unit> {
    val path = "users/${user.uid}"
    return try {
      val uid = requireUserId()
      check(uid == user.uid) { "Signed-in user changed." }
      val docRef = db.collection("users").document(uid)
      val existing = docRef.get().await()
      val safeName = (user.displayName?.takeIf { it.isNotBlank() } ?: "LinkGrab User").take(100)
      val safeEmail = (user.email?.takeIf { it.isNotBlank() } ?: "user@linkgrab.app").take(200)
      val safePhoto = user.photoUrl?.toString()?.take(500)

      if (!existing.exists()) {
        val payload =
          buildMap<String, Any> {
            put("userId", uid)
            put("displayName", safeName)
            put("email", safeEmail)
            if (safePhoto != null) put("photoURL", safePhoto)
            put("legalAccepted", false)
            put(
              "settings",
              UserSettings(themeMode = initialThemeMode).toMap(),
            )
            put("createdAt", FieldValue.serverTimestamp())
            put("updatedAt", FieldValue.serverTimestamp())
          }
        docRef.set(payload).await()
      } else {
        val updates =
          buildMap<String, Any> {
            put("displayName", safeName)
            put("email", safeEmail)
            if (safePhoto != null) put("photoURL", safePhoto)
            put("updatedAt", FieldValue.serverTimestamp())
          }
        docRef.update(updates).await()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  suspend fun acceptLegalTerms(userId: String): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      db.collection("users")
        .document(uid)
        .update(
          mapOf(
            "legalAccepted" to true,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun updateSettings(userId: String, settings: UserSettings): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      val trimmedUrl = settings.backendBaseUrl.trim().trimEnd('/')
      val normalizedBackendUrl =
        when {
          trimmedUrl.isEmpty() -> UserSettings.DEFAULT_BACKEND_BASE_URL
          trimmedUrl.startsWith("http://", ignoreCase = true) ->
            "https://${trimmedUrl.removePrefix("http://").removePrefix("HTTP://")}"
          trimmedUrl.contains("://") -> trimmedUrl
          else -> "https://$trimmedUrl"
        }.take(500)
      val safeSettings =
        settings.copy(backendBaseUrl = normalizedBackendUrl)
      db.collection("users")
        .document(uid)
        .update(
          mapOf(
            "settings" to safeSettings.toMap(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun checkAndConsumeHourlyQuota(userId: String): Result<Int> {
    val path = "rateLimits/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      val docRef = db.collection("rateLimits").document(uid)
      val snap = docRef.get().await()
      val nowMs = System.currentTimeMillis()

      if (!snap.exists()) {
        docRef
          .set(
            mapOf(
              "userId" to uid,
              "count" to 1,
              "windowStart" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
        return Result.success((HOURLY_DOWNLOAD_LIMIT - 1).toInt())
      }

      val data = snap.data.orEmpty()
      val currentCount = (data["count"] as? Number)?.toLong() ?: 0L
      val windowStart = (data["windowStart"] as? Timestamp)?.toDate()?.time ?: nowMs

      if (nowMs - windowStart >= ONE_HOUR_MS) {
        docRef
          .update(
            mapOf(
              "count" to 1,
              "windowStart" to FieldValue.serverTimestamp(),
              "updatedAt" to FieldValue.serverTimestamp(),
            )
          )
          .await()
        return Result.success((HOURLY_DOWNLOAD_LIMIT - 1).toInt())
      }

      if (currentCount >= HOURLY_DOWNLOAD_LIMIT) {
        return Result.failure(
          IllegalStateException(
            "Hourly limit reached (10 downloads/hour). Please wait before starting another download."
          )
        )
      }

      val nextCount = currentCount + 1
      docRef
        .update(
          mapOf(
            "count" to nextCount,
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success((HOURLY_DOWNLOAD_LIMIT - nextCount).toInt())
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, path)
      Result.failure(e)
    }
  }

  suspend fun createDownloadJob(
    userId: String,
    url: String,
    title: String,
    uploader: String,
    thumbnailUrl: String?,
    format: MediaFormat,
    quality: MediaQuality,
  ): Result<String> {
    var docPath = "users/$userId/downloads"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      val docRef = db.collection("users").document(uid).collection("downloads").document()
      docPath = docRef.path

      val payload =
        mapOf(
          "userId" to uid,
          "url" to url.take(2048),
          "title" to title.ifBlank { "Untitled Media" }.take(300),
          "uploader" to uploader.take(200),
          "thumbnail" to thumbnailUrl?.take(1000),
          "format" to format.name,
          "quality" to quality.label,
          "status" to DownloadStatus.QUEUED.wireValue,
          "progress" to 0,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ).filterValues { it != null } as Map<String, Any>

      docRef.set(payload).await()
      Result.success(docRef.id)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docPath)
      Result.failure(e)
    }
  }

  suspend fun updateJobProcessing(userId: String, jobId: String, progress: Int): Result<Unit> {
    val path = "users/$userId/downloads/$jobId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      db.collection("users")
        .document(uid)
        .collection("downloads")
        .document(jobId)
        .update(
          mapOf(
            "status" to DownloadStatus.PROCESSING.wireValue,
            "progress" to progress.coerceIn(0, 99),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun markJobReady(
    userId: String,
    jobId: String,
    localUri: String?,
    storagePath: String?,
  ): Result<Unit> {
    val path = "users/$userId/downloads/$jobId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      val payload =
        mapOf(
          "status" to DownloadStatus.READY.wireValue,
          "progress" to 100,
          "localUri" to localUri?.take(1000),
          "storagePath" to storagePath?.take(500),
          "updatedAt" to FieldValue.serverTimestamp(),
        ).filterValues { it != null } as Map<String, Any>

      db.collection("users")
        .document(uid)
        .collection("downloads")
        .document(jobId)
        .update(payload)
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun markJobFailed(userId: String, jobId: String, errorMessage: String): Result<Unit> {
    val path = "users/$userId/downloads/$jobId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      db.collection("users")
        .document(uid)
        .collection("downloads")
        .document(jobId)
        .update(
          mapOf(
            "status" to DownloadStatus.FAILED.wireValue,
            "error" to errorMessage.take(500),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        )
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun deleteDownloadJob(userId: String, jobId: String): Result<Unit> {
    val path = "users/$userId/downloads/$jobId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      db.collection("users")
        .document(uid)
        .collection("downloads")
        .document(jobId)
        .delete()
        .await()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  suspend fun clearHistory(
    userId: String,
    onProgress: suspend (Int, String) -> Unit = { _, _ -> },
  ): Result<Unit> {
    val path = "users/$userId/downloads"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      onProgress(15, "Loading Firestore download records…")
      val docs =
        db.collection("users").document(uid).collection("downloads").get().await().documents
      if (docs.isEmpty()) {
        onProgress(100, "Download history already empty")
        return Result.success(Unit)
      }
      val chunks = docs.chunked(450)
      var deletedCount = 0
      chunks.forEachIndexed { index, chunk ->
        val batch = db.batch()
        chunk.forEach { batch.delete(it.reference) }
        batch.commit().await()
        deletedCount += chunk.size
        val pct = 20 + (((index + 1).toFloat() / chunks.size.toFloat()) * 75f).toInt()
        onProgress(pct.coerceIn(20, 95), "Removed $deletedCount of ${docs.size} Firestore records")
      }
      onProgress(100, "Firestore history cleared")
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  suspend fun deleteAllUserData(
    userId: String,
    onProgress: suspend (Int, String) -> Unit = { _, _ -> },
  ): Result<Unit> {
    val path = "users/$userId"
    return try {
      val uid = requireUserId()
      check(uid == userId)
      clearHistory(uid) { subPct, detail ->
        val scaled = 10 + ((subPct / 100f) * 55f).toInt()
        onProgress(scaled, detail)
      }.getOrThrow()
      onProgress(75, "Removing hourly quota record…")
      db.collection("rateLimits").document(uid).delete().await()
      onProgress(90, "Removing Firestore profile document…")
      db.collection("users").document(uid).delete().await()
      onProgress(100, "All Firestore account data deleted")
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }
}
