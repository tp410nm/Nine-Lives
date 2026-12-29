package com.example.data.upload

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.data.firebase.NineLivesFirestoreRepository
import com.example.data.local.LocalUploadEntity
import com.example.data.local.NineLivesDao
import com.example.data.model.AuditSeverity
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.UploadSessionDoc
import com.example.data.model.UploadStatus
import com.example.data.model.categorizeMimeType
import com.example.data.model.deterministicDocId
import com.example.data.network.GoogleOAuthManager
import com.example.data.network.NetworkClient
import com.example.domain.RoutingResult
import com.example.domain.StorageRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Real Google Drive API v3 resumable chunked upload manager.
 *
 * - Reads files safely via Android Storage Access Framework ContentResolver (no broad storage perms).
 * - Routes via quota-verified StorageRouter (supports manual override & automatic balancing).
 * - Prevents duplicate concurrent uploads using deterministic `dedupeKey`.
 * - Tracks real byte-level upload progress (chunks of 256 KB * 4 = 1 MB).
 * - Probes Google resumable session status (HTTP 308 Range header) for safe retries after interruptions.
 */
class UploadManager(
    private val context: Context,
    private val dao: NineLivesDao,
    private val firestoreRepo: NineLivesFirestoreRepository,
    private val oAuthManager: GoogleOAuthManager,
    private val httpClient: OkHttpClient = NetworkClient.okHttpClient
) {
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val pausedSessions = ConcurrentHashMap.newKeySet<String>()

    fun enqueueUpload(
        scope: CoroutineScope,
        userId: String,
        contentUri: Uri,
        accounts: List<StorageAccountDoc>,
        strategy: RoutingStrategy,
        primaryAccountId: String?,
        manualAccountId: String?,
        targetFolderId: String?,
        targetProviderFolderId: String?,
        targetVirtualFolderPath: String,
        onDuplicateDetected: (String) -> Unit,
        onRoutingRejected: (String) -> Unit
    ) {
        scope.launch(Dispatchers.IO) {
            val metadata = readUriMetadata(contentUri)
            if (metadata == null) {
                withContext(Dispatchers.Main) {
                    onRoutingRejected("Could not read selected file metadata.")
                }
                return@launch
            }

            val (fileName, mimeType, fileSize) = metadata
            val dedupeKey = deterministicDocId("upl", userId, fileName, fileSize.toString(), manualAccountId ?: "auto")

            val existingDuplicate = dao.findActiveDuplicateUpload(userId, dedupeKey)
            if (existingDuplicate != null) {
                withContext(Dispatchers.Main) {
                    onDuplicateDetected("$fileName is already queued or uploading.")
                }
                return@launch
            }

            val routing = StorageRouter.selectAccount(
                accounts = accounts,
                fileSizeBytes = fileSize,
                strategy = strategy,
                manualAccountId = manualAccountId,
                primaryAccountId = primaryAccountId
            )

            val selectedAccount = when (routing) {
                is RoutingResult.Rejected -> {
                    withContext(Dispatchers.Main) { onRoutingRejected(routing.reason) }
                    return@launch
                }
                is RoutingResult.Selected -> routing.account
            }

            val sessionId = "up_${UUID.randomUUID().toString().replace("-", "").take(20)}"
            val localEntity = LocalUploadEntity(
                sessionId = sessionId,
                userId = userId,
                contentUri = contentUri.toString(),
                fileName = fileName,
                mimeType = mimeType,
                totalBytes = fileSize,
                uploadedBytes = 0L,
                targetAccountId = selectedAccount.id,
                targetFolderId = targetFolderId,
                targetProviderFolderId = targetProviderFolderId,
                resumableUploadUrl = null,
                status = UploadStatus.QUEUED.name,
                retryCount = 0,
                dedupeKey = dedupeKey,
                errorMessage = null,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            dao.upsertUpload(localEntity)
            firestoreRepo.upsertUploadSession(
                UploadSessionDoc(
                    id = sessionId,
                    userId = userId,
                    fileName = fileName,
                    mimeType = mimeType,
                    totalBytes = fileSize,
                    uploadedBytes = 0L,
                    targetAccountId = selectedAccount.id,
                    targetAccountEmail = selectedAccount.googleEmail,
                    targetFolderId = targetFolderId,
                    status = UploadStatus.QUEUED.name,
                    retryCount = 0L,
                    dedupeKey = dedupeKey
                )
            )
            firestoreRepo.logAudit(
                action = "UPLOAD_QUEUED",
                severity = AuditSeverity.INFO,
                message = "Queued $fileName -> ${selectedAccount.googleEmail} (${routing.reason})",
                accountId = selectedAccount.id
            )

            launchSessionUpload(scope, localEntity, selectedAccount.googleEmail, targetVirtualFolderPath)
        }
    }

    fun retryUpload(
        scope: CoroutineScope,
        sessionId: String,
        targetAccountEmail: String,
        targetVirtualFolderPath: String = "/"
    ) {
        scope.launch(Dispatchers.IO) {
            val entity = dao.getUpload(sessionId) ?: return@launch
            if (entity.status == UploadStatus.COMPLETED.name) return@launch
            pausedSessions.remove(sessionId)
            val updated = entity.copy(
                status = UploadStatus.QUEUED.name,
                retryCount = entity.retryCount + 1,
                errorMessage = null,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            dao.upsertUpload(updated)
            launchSessionUpload(scope, updated, targetAccountEmail, targetVirtualFolderPath)
        }
    }

    fun pauseUpload(scope: CoroutineScope, sessionId: String) {
        pausedSessions.add(sessionId)
        activeJobs[sessionId]?.cancel()
        scope.launch(Dispatchers.IO) {
            val entity = dao.getUpload(sessionId) ?: return@launch
            if (entity.status == UploadStatus.UPLOADING.name || entity.status == UploadStatus.QUEUED.name) {
                val paused = entity.copy(status = UploadStatus.PAUSED.name, updatedAtEpochMs = System.currentTimeMillis())
                dao.upsertUpload(paused)
                firestoreRepo.upsertUploadSession(
                    UploadSessionDoc(
                        id = paused.sessionId,
                        userId = paused.userId,
                        fileName = paused.fileName,
                        mimeType = paused.mimeType,
                        totalBytes = paused.totalBytes,
                        uploadedBytes = paused.uploadedBytes,
                        targetAccountId = paused.targetAccountId,
                        targetFolderId = paused.targetFolderId,
                        status = UploadStatus.PAUSED.name,
                        retryCount = paused.retryCount.toLong(),
                        dedupeKey = paused.dedupeKey
                    )
                )
            }
        }
    }

    fun cancelUpload(scope: CoroutineScope, sessionId: String) {
        pausedSessions.add(sessionId)
        activeJobs[sessionId]?.cancel()
        scope.launch(Dispatchers.IO) {
            val entity = dao.getUpload(sessionId) ?: return@launch
            val cancelled = entity.copy(
                status = UploadStatus.CANCELLED.name,
                resumableUploadUrl = null,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            dao.upsertUpload(cancelled)
            firestoreRepo.upsertUploadSession(
                UploadSessionDoc(
                    id = cancelled.sessionId,
                    userId = cancelled.userId,
                    fileName = cancelled.fileName,
                    mimeType = cancelled.mimeType,
                    totalBytes = cancelled.totalBytes,
                    uploadedBytes = cancelled.uploadedBytes,
                    targetAccountId = cancelled.targetAccountId,
                    targetFolderId = cancelled.targetFolderId,
                    status = UploadStatus.CANCELLED.name,
                    retryCount = cancelled.retryCount.toLong(),
                    dedupeKey = cancelled.dedupeKey
                )
            )
        }
    }

    private fun launchSessionUpload(
        scope: CoroutineScope,
        initial: LocalUploadEntity,
        targetAccountEmail: String,
        targetVirtualFolderPath: String
    ) {
        activeJobs[initial.sessionId]?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            var current = initial
            try {
                val accountId = current.targetAccountId
                    ?: throw IllegalStateException("Upload session has no destination account.")
                val token = oAuthManager.getValidAccessToken(accountId).getOrThrow()

                // 1. Initiate resumable session if missing
                val uploadUrl = current.resumableUploadUrl?.takeIf { it.isNotBlank() }
                    ?: initiateResumableSession(
                        accessToken = token,
                        fileName = current.fileName,
                        mimeType = current.mimeType,
                        totalBytes = current.totalBytes,
                        providerParentId = current.targetProviderFolderId
                    )

                current = current.copy(
                    resumableUploadUrl = uploadUrl,
                    status = UploadStatus.UPLOADING.name,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                dao.upsertUpload(current)
                syncSessionDoc(current, targetAccountEmail, null)

                // 2. Probe remote offset if resuming an interrupted upload
                var offset = if (current.uploadedBytes > 0L) {
                    probeResumableOffset(uploadUrl, current.totalBytes) ?: 0L
                } else {
                    0L
                }

                // 3. Stream chunks using ContentResolver
                val uri = Uri.parse(current.contentUri)
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Unable to open selected file stream.")

                var createdProviderFileId: String? = null
                inputStream.use { stream ->
                    skipFully(stream, offset)
                    val buffer = ByteArray(CHUNK_SIZE_BYTES)
                    var lastFirestoreSyncMs = 0L

                    while (offset < current.totalBytes || (current.totalBytes == 0L && offset == 0L)) {
                        if (pausedSessions.contains(current.sessionId)) return@launch

                        val bytesRead = if (current.totalBytes == 0L) 0 else readChunk(stream, buffer)
                        if (bytesRead <= 0 && current.totalBytes > 0L) break

                        val endByte = (offset + bytesRead - 1).coerceAtLeast(0L)
                        val rangeHeader = if (current.totalBytes == 0L) {
                            "bytes */0"
                        } else {
                            "bytes $offset-$endByte/${current.totalBytes}"
                        }

                        val chunkBody = buffer.copyOf(bytesRead.coerceAtLeast(0))
                            .toRequestBody(current.mimeType.toMediaType())

                        val putRequest = Request.Builder()
                            .url(uploadUrl)
                            .put(chunkBody)
                            .header("Content-Range", rangeHeader)
                            .header("Content-Type", current.mimeType)
                            .build()

                        httpClient.newCall(putRequest).execute().use { resp ->
                            when (resp.code) {
                                200, 201 -> {
                                    val json = resp.body?.string().orEmpty()
                                    createdProviderFileId = try {
                                        JSONObject(json).optString("id").takeIf { it.isNotBlank() }
                                    } catch (_: Exception) {
                                        null
                                    }
                                    offset = current.totalBytes
                                }
                                308 -> {
                                    val range = resp.header("Range")
                                    val confirmedEnd = parseRangeEnd(range)
                                    offset = if (confirmedEnd != null) confirmedEnd + 1 else offset + bytesRead
                                }
                                else -> {
                                    val errBody = resp.body?.string().orEmpty().take(300)
                                    val message = when (resp.code) {
                                        403 -> "Insufficient storage or Drive permission denied."
                                        404 -> "Resumable upload session expired. Tap retry to start fresh."
                                        429 -> "Rate limited by Google Drive. Please retry shortly."
                                        else -> "Upload failed (HTTP ${resp.code}): $errBody"
                                    }
                                    throw IllegalStateException(message)
                                }
                            }
                        }

                        current = current.copy(
                            uploadedBytes = offset.coerceAtMost(current.totalBytes),
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                        dao.upsertUpload(current)

                        val now = System.currentTimeMillis()
                        if (now - lastFirestoreSyncMs > 1200L || offset >= current.totalBytes) {
                            syncSessionDoc(current, targetAccountEmail, createdProviderFileId)
                            lastFirestoreSyncMs = now
                        }

                        if (current.totalBytes == 0L) break
                    }
                }

                // 4. Mark complete and upsert virtual file record immediately
                current = current.copy(
                    status = UploadStatus.COMPLETED.name,
                    uploadedBytes = current.totalBytes,
                    resumableUploadUrl = null,
                    errorMessage = null,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                dao.upsertUpload(current)
                syncSessionDoc(current, targetAccountEmail, createdProviderFileId)

                val createdId = createdProviderFileId
                if (!createdId.isNullOrBlank()) {
                    val fileDocId = deterministicDocId("fil", accountId, createdId)
                    val virtualPath = if (targetVirtualFolderPath == "/" || targetVirtualFolderPath.isBlank()) {
                        "/${current.fileName}"
                    } else {
                        "${targetVirtualFolderPath.trimEnd('/')}/${current.fileName}"
                    }
                    firestoreRepo.upsertFilesBatch(
                        listOf(
                            UnifiedFileDoc(
                                id = fileDocId,
                                userId = current.userId,
                                storageAccountId = accountId,
                                providerFileId = createdId,
                                name = current.fileName,
                                mimeType = current.mimeType,
                                category = categorizeMimeType(current.mimeType, current.fileName).name,
                                sizeBytes = current.totalBytes,
                                folderId = current.targetFolderId,
                                providerParentId = current.targetProviderFolderId,
                                virtualPath = virtualPath.take(2048),
                                trashed = false,
                                driveModifiedEpochMs = System.currentTimeMillis()
                            )
                        )
                    )
                }

                firestoreRepo.logAudit(
                    action = "UPLOAD_COMPLETED",
                    severity = AuditSeverity.INFO,
                    message = "Uploaded ${current.fileName} to $targetAccountEmail.",
                    accountId = accountId
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = e.localizedMessage ?: "Upload failed."
                val clearUrl = msg.contains("expired", ignoreCase = true)
                current = current.copy(
                    status = UploadStatus.FAILED.name,
                    resumableUploadUrl = if (clearUrl) null else current.resumableUploadUrl,
                    errorMessage = msg,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
                dao.upsertUpload(current)
                syncSessionDoc(current, targetAccountEmail, null)
                firestoreRepo.logAudit(
                    action = "UPLOAD_FAILED",
                    severity = AuditSeverity.ERROR,
                    message = "Upload failed for ${current.fileName}: $msg",
                    accountId = current.targetAccountId
                )
            } finally {
                activeJobs.remove(initial.sessionId)
            }
        }
        activeJobs[initial.sessionId] = job
    }

    private fun initiateResumableSession(
        accessToken: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long,
        providerParentId: String?
    ): String {
        val metadata = JSONObject().apply {
            put("name", fileName)
            if (!providerParentId.isNullOrBlank()) {
                put("parents", JSONArray().put(providerParentId))
            }
        }.toString()

        val request = Request.Builder()
            .url("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id,name,mimeType,size,parents,webViewLink,md5Checksum")
            .post(metadata.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", mimeType)
            .header("X-Upload-Content-Length", totalBytes.toString())
            .build()

        httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("Could not start resumable upload (HTTP ${resp.code}).")
            }
            return resp.header("Location")?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Google Drive did not return a resumable upload Location header.")
        }
    }

    private fun probeResumableOffset(uploadUrl: String, totalBytes: Long): Long? {
        val req = Request.Builder()
            .url(uploadUrl)
            .put(ByteArray(0).toRequestBody(null))
            .header("Content-Range", "bytes */$totalBytes")
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 308) {
                    parseRangeEnd(resp.header("Range"))?.plus(1L) ?: 0L
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun syncSessionDoc(
        entity: LocalUploadEntity,
        targetAccountEmail: String,
        providerFileId: String?
    ) {
        firestoreRepo.upsertUploadSession(
            UploadSessionDoc(
                id = entity.sessionId,
                userId = entity.userId,
                fileName = entity.fileName,
                mimeType = entity.mimeType,
                totalBytes = entity.totalBytes,
                uploadedBytes = entity.uploadedBytes,
                targetAccountId = entity.targetAccountId,
                targetAccountEmail = targetAccountEmail,
                targetFolderId = entity.targetFolderId,
                providerFileId = providerFileId,
                status = entity.status,
                retryCount = entity.retryCount.toLong(),
                dedupeKey = entity.dedupeKey,
                errorMessage = entity.errorMessage
            )
        )
    }

    private fun readUriMetadata(uri: Uri): Triple<String, String, Long>? {
        val resolver = context.contentResolver
        var name = "upload_file"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) cursor.getString(nameIdx)?.let { name = it }
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        if (size < 0L) {
            size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: 0L
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        return Triple(name, mime, size.coerceAtLeast(0L))
    }

    private fun readChunk(stream: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val read = stream.read(buffer, total, buffer.size - total)
            if (read <= 0) break
            total += read
        }
        return total
    }

    private fun skipFully(stream: InputStream, bytesToSkip: Long) {
        var remaining = bytesToSkip
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped <= 0L) {
                if (stream.read() == -1) break
                remaining -= 1L
            } else {
                remaining -= skipped
            }
        }
    }

    private fun parseRangeEnd(rangeHeader: String?): Long? {
        if (rangeHeader.isNullOrBlank()) return null
        // Format: "bytes=0-1048575"
        val afterDash = rangeHeader.substringAfter("-", "")
        return afterDash.toLongOrNull()
    }

    companion object {
        // 1 MiB chunk (multiple of Google Drive's required 256 KiB granularity)
        private const val CHUNK_SIZE_BYTES = 1024 * 1024
    }
}
