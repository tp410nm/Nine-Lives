package com.example.data.sync

import com.example.data.firebase.NineLivesFirestoreRepository
import com.example.data.local.LocalSyncStateEntity
import com.example.data.local.NineLivesDao
import com.example.data.model.AccountStatus
import com.example.data.model.AuditSeverity
import com.example.data.model.DRIVE_FOLDER_MIME
import com.example.data.model.QuotaStatus
import com.example.data.model.StorageAccountDoc
import com.example.data.model.SyncState
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.categorizeMimeType
import com.example.data.model.deterministicDocId
import com.example.data.network.DriveFileDto
import com.example.data.network.GoogleDriveApi
import com.example.data.network.GoogleOAuthManager
import com.example.data.network.NetworkClient
import com.example.domain.VirtualPathReconstructor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import retrofit2.Response
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

data class SyncSummary(
    val accountId: String,
    val email: String,
    val mode: String, // "INCREMENTAL" or "INITIAL"
    val foldersUpserted: Int,
    val filesUpserted: Int,
    val itemsRemoved: Int
)

private class RateLimitedException(message: String) : Exception(message)

/**
 * Incremental Google Drive API v3 sync engine.
 *
 * - Never wipes/recreates file records on sync; preserves deterministic IDs & metadata.
 * - Uses Drive Changes API (`changes/startPageToken` + `changes.list`) for incremental sync.
 * - Full pagination for both initial crawl and incremental deltas.
 * - Reconstructs full nested folder hierarchies via `VirtualPathReconstructor`.
 * - Exponential backoff retry on HTTP 429 / 5xx and transient IO errors.
 * - Strictly isolated per account; a failing account never impacts others.
 */
class DriveSyncEngine(
    private val firestoreRepo: NineLivesFirestoreRepository,
    private val dao: NineLivesDao,
    private val oAuthManager: GoogleOAuthManager,
    private val driveApi: GoogleDriveApi = NetworkClient.driveApi
) {

    suspend fun refreshQuota(account: StorageAccountDoc): Result<Unit> {
        return try {
            val token = oAuthManager.getValidAccessToken(account.id).getOrElse { err ->
                if (err is GoogleOAuthManager.ReauthRequiredException) {
                    firestoreRepo.updateAccountStatus(
                        accountId = account.id,
                        status = AccountStatus.NEEDS_REAUTH,
                        errorMessage = err.message
                    )
                }
                return Result.failure(err)
            }

            val resp = executeWithRetry { driveApi.getAbout("Bearer $token") }
            if (resp.code() == 401) {
                firestoreRepo.updateAccountStatus(
                    accountId = account.id,
                    status = AccountStatus.NEEDS_REAUTH,
                    errorMessage = "Reconnect this Drive."
                )
                return Result.failure(GoogleOAuthManager.ReauthRequiredException("Auth expired (401)."))
            }
            if (!resp.isSuccessful) {
                val status = if (resp.code() == 429) AccountStatus.RATE_LIMITED else AccountStatus.ERROR
                val msg = "Quota check failed (HTTP ${resp.code()})."
                firestoreRepo.updateAccountStatus(account.id, status = status, errorMessage = msg)
                firestoreRepo.updateAccountQuota(account.id, QuotaStatus.UNAVAILABLE, 0L, 0L, 0L)
                val ex = if (resp.code() == 429) RateLimitedException(msg) else IllegalStateException(msg)
                return Result.failure(ex)
            }

            val quota = resp.body()?.storageQuota
            val limit = quota?.limit?.toLongOrNull() ?: 0L
            val usage = quota?.usage?.toLongOrNull() ?: 0L
            val (quotaStatus, available) = if (limit > 0L) {
                val free = (limit - usage).coerceAtLeast(0L)
                val qState = if (free == 0L) QuotaStatus.FULL else QuotaStatus.VERIFIED
                qState to free
            } else {
                // Never treat unknown/unlimited/missing limit as infinite free bytes.
                QuotaStatus.UNKNOWN to 0L
            }

            firestoreRepo.updateAccountQuota(
                accountId = account.id,
                quotaStatus = quotaStatus,
                limitBytes = limit,
                usageBytes = usage,
                availableBytes = available
            )
            firestoreRepo.updateAccountStatus(
                accountId = account.id,
                status = AccountStatus.READY,
                clearError = true
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            firestoreRepo.updateAccountStatus(
                accountId = account.id,
                status = AccountStatus.ERROR,
                errorMessage = e.localizedMessage ?: "Quota refresh failed."
            )
            Result.failure(e)
        }
    }

    suspend fun syncAccount(
        userId: String,
        account: StorageAccountDoc,
        existingFolders: List<VirtualFolderDoc>,
        forceFullSync: Boolean = false
    ): Result<SyncSummary> {
        if (account.accountStatus == AccountStatus.DISCONNECTED) {
            return Result.failure(IllegalStateException("${account.googleEmail} disconnected."))
        }

        firestoreRepo.updateAccountStatus(
            accountId = account.id,
            status = account.accountStatus,
            syncState = SyncState.SYNCING,
            clearError = true
        )

        return try {
            val token = oAuthManager.getValidAccessToken(account.id).getOrElse { err ->
                val newStatus = if (err is GoogleOAuthManager.ReauthRequiredException) {
                    AccountStatus.NEEDS_REAUTH
                } else AccountStatus.ERROR
                firestoreRepo.updateAccountStatus(
                    accountId = account.id,
                    status = newStatus,
                    syncState = SyncState.ERROR,
                    errorMessage = err.message
                )
                return Result.failure(err)
            }

            // Refresh quota; abort immediately if auth was revoked or rate-limited
            val quotaRes = refreshQuota(account)
            quotaRes.exceptionOrNull()?.let { qErr ->
                if (qErr is GoogleOAuthManager.ReauthRequiredException || qErr is RateLimitedException) {
                    firestoreRepo.updateAccountStatus(
                        accountId = account.id,
                        status = if (qErr is GoogleOAuthManager.ReauthRequiredException) {
                            AccountStatus.NEEDS_REAUTH
                        } else AccountStatus.RATE_LIMITED,
                        syncState = SyncState.ERROR,
                        errorMessage = qErr.message
                    )
                    return Result.failure(qErr)
                }
            }

            val localState = dao.getSyncState(userId, account.id)
            val savedCursor = if (forceFullSync) null else (localState?.changesPageToken ?: account.syncCursor)

            val accountFolders = existingFolders
                .filter { it.storageAccountId == account.id }
                .associateBy { it.providerFolderId }
                .toMutableMap()

            if (!savedCursor.isNullOrBlank()) {
                syncIncremental(userId, account, token, savedCursor, accountFolders, localState)
            } else {
                syncInitial(userId, account, token, accountFolders)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: "Sync failed."
            val status = when (e) {
                is GoogleOAuthManager.ReauthRequiredException -> AccountStatus.NEEDS_REAUTH
                is RateLimitedException -> AccountStatus.RATE_LIMITED
                else -> AccountStatus.ERROR
            }
            firestoreRepo.updateAccountStatus(
                accountId = account.id,
                status = status,
                syncState = SyncState.ERROR,
                errorMessage = msg
            )
            val existingLocal = dao.getSyncState(userId, account.id)
            dao.upsertSyncState(
                LocalSyncStateEntity(
                    accountId = account.id,
                    userId = userId,
                    changesPageToken = existingLocal?.changesPageToken ?: account.syncCursor,
                    lastFullSyncEpochMs = existingLocal?.lastFullSyncEpochMs ?: 0L,
                    lastIncrementalSyncEpochMs = existingLocal?.lastIncrementalSyncEpochMs ?: 0L,
                    lastError = msg
                )
            )
            firestoreRepo.logAudit(
                action = "SYNC_FAILED",
                severity = AuditSeverity.ERROR,
                message = "Sync failed (${account.googleEmail}): $msg",
                accountId = account.id
            )
            Result.failure(e)
        }
    }

    private suspend fun syncInitial(
        userId: String,
        account: StorageAccountDoc,
        token: String,
        folderMap: MutableMap<String, VirtualFolderDoc>
    ): Result<SyncSummary> {
        val bearer = "Bearer $token"

        // Capture startPageToken before crawling so concurrent Drive edits aren't missed.
        val tokenResp = executeWithRetry { driveApi.getStartPageToken(bearer) }
        if (tokenResp.code() == 401) {
            throw GoogleOAuthManager.ReauthRequiredException("Auth expired during sync.")
        }
        if (tokenResp.code() == 429) {
            throw RateLimitedException("Drive rate limit reached (429).")
        }
        if (!tokenResp.isSuccessful) {
            throw IllegalStateException("Failed to get change token (HTTP ${tokenResp.code()}).")
        }
        val startPageToken = tokenResp.body()?.startPageToken

        val collectedFolders = mutableListOf<DriveFileDto>()
        val collectedFiles = mutableListOf<DriveFileDto>()

        var pageToken: String? = null
        var safetyPages = 0
        do {
            val listResp = executeWithRetry {
                driveApi.listFiles(
                    bearer = bearer,
                    query = null,
                    pageSize = 200,
                    pageToken = pageToken
                )
            }
            if (listResp.code() == 401) {
                throw GoogleOAuthManager.ReauthRequiredException("Auth expired during sync.")
            }
            if (listResp.code() == 429) {
                throw RateLimitedException("Drive rate limit reached (429).")
            }
            if (!listResp.isSuccessful) {
                throw IllegalStateException("Drive listing failed (HTTP ${listResp.code()}).")
            }
            val body = listResp.body() ?: break
            for (dto in body.files) {
                if (dto.id.isBlank()) continue
                if (dto.mimeType == DRIVE_FOLDER_MIME) {
                    collectedFolders.add(dto)
                } else {
                    collectedFiles.add(dto)
                }
            }
            pageToken = body.nextPageToken
            safetyPages++
        } while (!pageToken.isNullOrBlank() && safetyPages < 50)

        // First populate folder map so virtual paths can be reconstructed accurately.
        for (dto in collectedFolders) {
            val docId = deterministicDocId("fld", account.id, dto.id)
            val parentProviderId = dto.parents?.firstOrNull()
            folderMap[dto.id] = VirtualFolderDoc(
                id = docId,
                userId = userId,
                storageAccountId = account.id,
                providerFolderId = dto.id,
                name = dto.name.ifBlank { "Untitled Folder" },
                parentFolderId = parentProviderId?.let { deterministicDocId("fld", account.id, it) },
                providerParentId = parentProviderId,
                virtualPath = "/",
                trashed = dto.trashed == true
            )
        }
        val folderPaths = VirtualPathReconstructor.buildFolderPaths(folderMap.values)
        val finalFolders = folderMap.values.map { f ->
            f.copy(virtualPath = folderPaths[f.providerFolderId] ?: "/${f.name}")
        }
        firestoreRepo.upsertFoldersBatch(finalFolders).getOrThrow()

        val finalFiles = collectedFiles.map { dto ->
            dtoToUnifiedFile(userId, account.id, dto, folderPaths)
        }
        firestoreRepo.upsertFilesBatch(finalFiles).getOrThrow()

        val now = System.currentTimeMillis()
        dao.upsertSyncState(
            LocalSyncStateEntity(
                accountId = account.id,
                userId = userId,
                changesPageToken = startPageToken,
                lastFullSyncEpochMs = now,
                lastIncrementalSyncEpochMs = now,
                lastError = null
            )
        )
        firestoreRepo.updateAccountStatus(
            accountId = account.id,
            status = AccountStatus.READY,
            syncState = SyncState.SYNCED,
            syncCursor = startPageToken,
            markSynced = true,
            clearError = true
        )
        firestoreRepo.logAudit(
            action = "SYNC_INITIAL_COMPLETED",
            severity = AuditSeverity.INFO,
            message = "Initial sync ${account.googleEmail}: ${finalFolders.size} folders, ${finalFiles.size} files.",
            accountId = account.id
        )
        return Result.success(
            SyncSummary(
                accountId = account.id,
                email = account.googleEmail,
                mode = "INITIAL",
                foldersUpserted = finalFolders.size,
                filesUpserted = finalFiles.size,
                itemsRemoved = 0
            )
        )
    }

    private suspend fun syncIncremental(
        userId: String,
        account: StorageAccountDoc,
        token: String,
        startCursor: String,
        folderMap: MutableMap<String, VirtualFolderDoc>,
        localState: LocalSyncStateEntity?
    ): Result<SyncSummary> {
        val bearer = "Bearer $token"
        var pageToken: String? = startCursor
        var newStartPageToken: String? = startCursor

        val changedFolders = mutableListOf<DriveFileDto>()
        val changedFiles = mutableListOf<DriveFileDto>()
        val removedIds = mutableListOf<String>()
        var safetyPages = 0

        do {
            val resp = executeWithRetry {
                driveApi.listChanges(bearer = bearer, pageToken = pageToken!!)
            }
            if (resp.code() == 401) {
                throw GoogleOAuthManager.ReauthRequiredException("Auth expired during sync.")
            }
            if (resp.code() == 429) {
                throw RateLimitedException("Drive rate limit reached (429).")
            }
            if (resp.code() == 410) {
                // Expired change token — gracefully re-baseline via full upsert (preserving IDs).
                return syncInitial(userId, account, token, folderMap)
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("Drive changes failed (HTTP ${resp.code()}).")
            }
            val body = resp.body() ?: break
            for (change in body.changes) {
                if (change.removed == true || change.file == null) {
                    if (change.fileId.isNotBlank()) removedIds.add(change.fileId)
                } else {
                    val file = change.file
                    if (file.id.isBlank()) continue
                    if (file.mimeType == DRIVE_FOLDER_MIME) {
                        changedFolders.add(file)
                    } else {
                        changedFiles.add(file)
                    }
                }
            }
            pageToken = body.nextPageToken
            if (!body.newStartPageToken.isNullOrBlank()) {
                newStartPageToken = body.newStartPageToken
            }
            safetyPages++
        } while (!pageToken.isNullOrBlank() && safetyPages < 50)

        val previousPaths = VirtualPathReconstructor.buildFolderPaths(folderMap.values)
        val changedFolderIds = mutableSetOf<String>()
        for (dto in changedFolders) {
            changedFolderIds.add(dto.id)
            val parentProviderId = dto.parents?.firstOrNull()
            folderMap[dto.id] = VirtualFolderDoc(
                id = deterministicDocId("fld", account.id, dto.id),
                userId = userId,
                storageAccountId = account.id,
                providerFolderId = dto.id,
                name = dto.name.ifBlank { "Untitled Folder" },
                parentFolderId = parentProviderId?.let { deterministicDocId("fld", account.id, it) },
                providerParentId = parentProviderId,
                virtualPath = "/",
                trashed = dto.trashed == true
            )
        }
        val folderPaths = VirtualPathReconstructor.buildFolderPaths(folderMap.values)
        // Upsert changed folders plus any descendant folders whose virtualPath shifted
        val foldersToUpsert = folderMap.values.filter { f ->
            val newPath = folderPaths[f.providerFolderId] ?: "/${f.name}"
            f.providerFolderId in changedFolderIds || previousPaths[f.providerFolderId] != newPath
        }.map { it.copy(virtualPath = folderPaths[it.providerFolderId] ?: "/${it.name}") }

        if (foldersToUpsert.isNotEmpty()) {
            firestoreRepo.upsertFoldersBatch(foldersToUpsert).getOrThrow()
        }

        val filesToUpsert = changedFiles.map { dto ->
            dtoToUnifiedFile(userId, account.id, dto, folderPaths)
        }
        if (filesToUpsert.isNotEmpty()) {
            firestoreRepo.upsertFilesBatch(filesToUpsert).getOrThrow()
        }

        var removedCount = 0
        for (removedProviderId in removedIds.distinct()) {
            val wasFolder = folderMap.remove(removedProviderId) != null
            if (wasFolder) {
                firestoreRepo.deleteFolderDoc(deterministicDocId("fld", account.id, removedProviderId))
            } else {
                firestoreRepo.deleteFileDoc(deterministicDocId("fil", account.id, removedProviderId))
            }
            removedCount++
        }

        val now = System.currentTimeMillis()
        dao.upsertSyncState(
            LocalSyncStateEntity(
                accountId = account.id,
                userId = userId,
                changesPageToken = newStartPageToken,
                lastFullSyncEpochMs = localState?.lastFullSyncEpochMs ?: 0L,
                lastIncrementalSyncEpochMs = now,
                lastError = null
            )
        )
        firestoreRepo.updateAccountStatus(
            accountId = account.id,
            status = AccountStatus.READY,
            syncState = SyncState.SYNCED,
            syncCursor = newStartPageToken,
            markSynced = true,
            clearError = true
        )
        if (foldersToUpsert.isNotEmpty() || filesToUpsert.isNotEmpty() || removedCount > 0) {
            firestoreRepo.logAudit(
                action = "SYNC_INCREMENTAL_COMPLETED",
                severity = AuditSeverity.INFO,
                message = "Synced ${account.googleEmail}: +${filesToUpsert.size} files, +${foldersToUpsert.size} folders, -$removedCount.",
                accountId = account.id
            )
        }
        return Result.success(
            SyncSummary(
                accountId = account.id,
                email = account.googleEmail,
                mode = "INCREMENTAL",
                foldersUpserted = foldersToUpsert.size,
                filesUpserted = filesToUpsert.size,
                itemsRemoved = removedCount
            )
        )
    }

    private fun dtoToUnifiedFile(
        userId: String,
        accountId: String,
        dto: DriveFileDto,
        folderPaths: Map<String, String>
    ): UnifiedFileDoc {
        val parentProviderId = dto.parents?.firstOrNull()
        val parentFolderId = parentProviderId?.let { deterministicDocId("fld", accountId, it) }
        val mime = dto.mimeType.ifBlank { "application/octet-stream" }
        val name = dto.name.ifBlank { "Untitled" }
        return UnifiedFileDoc(
            id = deterministicDocId("fil", accountId, dto.id),
            userId = userId,
            storageAccountId = accountId,
            providerFileId = dto.id,
            name = name,
            mimeType = mime,
            category = categorizeMimeType(mime, name).name,
            sizeBytes = dto.size?.toLongOrNull() ?: 0L,
            folderId = parentFolderId,
            providerParentId = parentProviderId,
            virtualPath = VirtualPathReconstructor.buildFilePath(name, parentProviderId, folderPaths),
            webViewLink = dto.webViewLink,
            thumbnailLink = dto.thumbnailLink,
            md5Checksum = dto.md5Checksum,
            trashed = dto.trashed == true,
            driveModifiedEpochMs = parseIsoEpochMs(dto.modifiedTime)
        )
    }

    private suspend fun <T> executeWithRetry(
        maxAttempts: Int = 3,
        block: suspend () -> Response<T>
    ): Response<T> {
        var attempt = 0
        var backoffMs = 800L
        while (true) {
            attempt++
            try {
                val resp = block()
                val retryable = resp.code() == 429 || resp.code() in 500..504
                if (!retryable || attempt >= maxAttempts) return resp
            } catch (e: IOException) {
                if (attempt >= maxAttempts) throw e
            }
            delay(backoffMs)
            backoffMs *= 2
        }
    }

    private fun parseIsoEpochMs(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        val formats = listOf(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'"
        )
        for (fmt in formats) {
            try {
                val parser = SimpleDateFormat(fmt, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                parser.parse(raw)?.let { return it.time }
            } catch (_: Exception) { }
        }
        return 0L
    }
}
