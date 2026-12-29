package com.example.data.firebase

import android.content.Context
import com.example.R
import com.example.data.model.AccountStatus
import com.example.data.model.AuditLogDoc
import com.example.data.model.AuditSeverity
import com.example.data.model.FileCategory
import com.example.data.model.MAX_CONNECTED_ACCOUNTS
import com.example.data.model.QuotaStatus
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.SyncState
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.UploadSessionDoc
import com.example.data.model.UploadStatus
import com.example.data.model.UserProfileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.deterministicDocId
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

/**
 * Firestore repository strictly scoped under `/users/{uid}/...` using the provisioned
 * custom database ID (`R.string.firestore_database_id`).
 *
 * Security & Consistency guarantees:
 * - Zero OAuth tokens or secrets are ever written to Firestore.
 * - Never includes `@DocumentId` key `"id"` in write payloads.
 * - Strips null optional values via `.filterValues { it != null }`.
 * - Preserves `createdAt` across all updates and uses `FieldValue.serverTimestamp()`.
 * - Disconnecting an account is strictly non-destructive (retains all file/folder metadata).
 */
class NineLivesFirestoreRepository(private val db: FirebaseFirestore) {

    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String =
        auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Please sign in with Google before accessing cloud storage data.")

    private fun userDoc(uid: String) = db.collection("users").document(uid)
    private fun accountsCol(uid: String) = userDoc(uid).collection("storageAccounts")
    private fun foldersCol(uid: String) = userDoc(uid).collection("folders")
    private fun filesCol(uid: String) = userDoc(uid).collection("files")
    private fun uploadsCol(uid: String) = userDoc(uid).collection("uploadSessions")
    private fun auditCol(uid: String) = userDoc(uid).collection("auditLogs")

    private fun <T> Flow<T>.handleSnapshotErrors(uid: String, path: String): Flow<T> = catch { error ->
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val toLog = firestoreError ?: (error as? Exception)
        if (toLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(toLog, OperationType.LIST, path)
        }
        throw error
    }

    // --- Observers ---

    fun observeProfile(): Flow<UserProfileDoc?> = flow {
        val uid = requireUserId()
        emitAll(
            userDoc(uid).snapshots()
                .map { snap -> snap.toObject(UserProfileDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid")
        )
    }

    fun observeAccounts(): Flow<List<StorageAccountDoc>> = flow {
        val uid = requireUserId()
        emitAll(
            accountsCol(uid).snapshots()
                .map { snap -> snap.toObjects(StorageAccountDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid/storageAccounts")
        )
    }

    fun observeFolders(): Flow<List<VirtualFolderDoc>> = flow {
        val uid = requireUserId()
        emitAll(
            foldersCol(uid).snapshots()
                .map { snap -> snap.toObjects(VirtualFolderDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid/folders")
        )
    }

    fun observeFiles(): Flow<List<UnifiedFileDoc>> = flow {
        val uid = requireUserId()
        emitAll(
            filesCol(uid).snapshots()
                .map { snap -> snap.toObjects(UnifiedFileDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid/files")
        )
    }

    fun observeUploadSessions(): Flow<List<UploadSessionDoc>> = flow {
        val uid = requireUserId()
        emitAll(
            uploadsCol(uid)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snap -> snap.toObjects(UploadSessionDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid/uploadSessions")
        )
    }

    fun observeAuditLogs(): Flow<List<AuditLogDoc>> = flow {
        val uid = requireUserId()
        emitAll(
            auditCol(uid)
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(150)
                .snapshots()
                .map { snap -> snap.toObjects(AuditLogDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .handleSnapshotErrors(uid, "users/$uid/auditLogs")
        )
    }

    // --- Profile ---

    suspend fun ensureUserProfile(): Result<Unit> {
        var path = "users/unknown"
        return try {
            val user = auth.currentUser ?: throw IllegalStateException("Not authenticated")
            val uid = user.uid
            val docRef = userDoc(uid)
            path = docRef.path
            val existing = docRef.get().await()
            val email = user.email?.takeIf { it.isNotBlank() }
                ?: if (user.isAnonymous) "guest-$uid@local.invalid" else "user-$uid@local.invalid"
            val displayName = user.displayName?.takeIf { it.isNotBlank() }
                ?: if (user.isAnonymous) "Guest" else email.substringBefore("@")
            if (!existing.exists()) {
                val payload = mapOf<String, Any?>(
                    "userId" to uid,
                    "email" to email.take(320),
                    "displayName" to displayName.take(120),
                    "avatarUrl" to sanitizeHttpsUrl(user.photoUrl?.toString()),
                    "routingStrategy" to RoutingStrategy.AUTOMATIC.name,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.set(payload).await()
            } else if (!user.isAnonymous) {
                // Sync profile after Guest links/upgrades to a Google account
                val existingEmail = existing.getString("email").orEmpty()
                val existingName = existing.getString("displayName").orEmpty()
                if (existingEmail.endsWith("@local.invalid")) {
                    // Ensure newly linked Google email/email_verified claims are present on the ID token
                    runCatching { user.getIdToken(true).await() }
                }
                val photoUrl = sanitizeHttpsUrl(user.photoUrl?.toString())
                val updates = mutableMapOf<String, Any>()
                if (existingEmail.endsWith("@local.invalid") && !email.endsWith("@local.invalid")) {
                    updates["email"] = email.take(320)
                }
                if ((existingName.isBlank() || existingName == "Guest") && displayName.isNotBlank()) {
                    updates["displayName"] = displayName.take(120)
                }
                if (photoUrl != null && existing.getString("avatarUrl") != photoUrl) {
                    updates["avatarUrl"] = photoUrl
                }
                if (updates.isNotEmpty()) {
                    updates["updatedAt"] = FieldValue.serverTimestamp()
                    docRef.update(updates).await()
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updateRoutingStrategy(strategy: RoutingStrategy): Result<Unit> {
        var path = "users/unknown"
        return try {
            val uid = requireUserId()
            val docRef = userDoc(uid)
            path = docRef.path
            docRef.update(
                mapOf(
                    "routingStrategy" to strategy.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            logAudit("ROUTING_STRATEGY_UPDATED", AuditSeverity.INFO, "Routing set to ${strategy.label}.")
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun setPrimaryAccount(accountId: String?): Result<Unit> {
        var path = "users/unknown/storageAccounts"
        return try {
            val uid = requireUserId()
            path = accountsCol(uid).path
            val snapshot = accountsCol(uid).get().await()
            if (accountId != null && snapshot.documents.none { it.id == accountId }) {
                return Result.failure(IllegalArgumentException("Account not found."))
            }
            val batch = db.batch()
            for (doc in snapshot.documents) {
                val shouldBePrimary = accountId != null && doc.id == accountId
                val current = doc.getBoolean("primaryAccount") ?: false
                if (current != shouldBePrimary) {
                    batch.update(
                        doc.reference,
                        mapOf(
                            "primaryAccount" to shouldBePrimary,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
            }
            if (accountId != null) {
                batch.update(
                    userDoc(uid),
                    mapOf(
                        "primaryAccountId" to accountId,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            } else {
                batch.update(
                    userDoc(uid),
                    mapOf(
                        "primaryAccountId" to FieldValue.delete(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
            }
            batch.commit().await()
            logAudit(
                action = "PRIMARY_ACCOUNT_CHANGED",
                severity = AuditSeverity.INFO,
                message = if (accountId != null) "Primary Drive updated." else "Primary Drive cleared.",
                accountId = accountId
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    // --- Storage Accounts (up to 9 independent accounts) ---

    suspend fun upsertConnectedAccount(
        accountId: String,
        googleEmail: String,
        displayName: String,
        avatarUrl: String?,
        accountColor: String,
        makePrimaryIfFirst: Boolean
    ): Result<String> {
        var path = "users/unknown/storageAccounts/$accountId"
        return try {
            val uid = requireUserId()
            val docRef = accountsCol(uid).document(accountId)
            path = docRef.path
            val existingSnap = docRef.get().await()

            if (!existingSnap.exists()) {
                val allAccounts = accountsCol(uid).get().await()
                if (allAccounts.size() >= MAX_CONNECTED_ACCOUNTS) {
                    return Result.failure(
                        IllegalStateException("Max $MAX_CONNECTED_ACCOUNTS Google Drives reached.")
                    )
                }
                val hasActivePrimary = allAccounts.documents.any {
                    it.getBoolean("primaryAccount") == true &&
                        it.getString("status") != AccountStatus.DISCONNECTED.name
                }
                val isFirst = makePrimaryIfFirst && !hasActivePrimary
                val payload = mapOf<String, Any?>(
                    "userId" to uid,
                    "googleEmail" to googleEmail.take(320),
                    "displayName" to displayName.ifBlank { googleEmail.substringBefore("@") }.take(120),
                    "avatarUrl" to sanitizeHttpsUrl(avatarUrl),
                    "accountColor" to accountColor.take(16),
                    "status" to AccountStatus.READY.name,
                    "quotaStatus" to QuotaStatus.UNKNOWN.name,
                    "quotaLimitBytes" to 0L,
                    "quotaUsageBytes" to 0L,
                    "availableBytes" to 0L,
                    "syncState" to SyncState.IDLE.name,
                    "primaryAccount" to isFirst,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.set(payload).await()
                if (isFirst) {
                    userDoc(uid).update(
                        mapOf(
                            "primaryAccountId" to accountId,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                }
                logAudit("ACCOUNT_CONNECTED", AuditSeverity.INFO, "Connected $googleEmail.", accountId = accountId)
            } else {
                // Reconnect preserves existing metadata, quota history, googleEmail, and file links.
                val update = mapOf<String, Any?>(
                    "displayName" to displayName.ifBlank { googleEmail.substringBefore("@") }.take(120),
                    "avatarUrl" to sanitizeHttpsUrl(avatarUrl),
                    "status" to AccountStatus.READY.name,
                    "lastErrorMessage" to FieldValue.delete(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                docRef.update(update).await()
                logAudit("ACCOUNT_RECONNECTED", AuditSeverity.INFO, "Reconnected $googleEmail.", accountId = accountId)
            }
            Result.success(accountId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updateAccountQuota(
        accountId: String,
        quotaStatus: QuotaStatus,
        limitBytes: Long,
        usageBytes: Long,
        availableBytes: Long
    ): Result<Unit> {
        var path = "users/unknown/storageAccounts/$accountId"
        return try {
            val uid = requireUserId()
            val docRef = accountsCol(uid).document(accountId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "quotaStatus" to quotaStatus.name,
                    "quotaLimitBytes" to limitBytes.coerceAtLeast(0L),
                    "quotaUsageBytes" to usageBytes.coerceAtLeast(0L),
                    "availableBytes" to availableBytes.coerceAtLeast(0L),
                    "lastQuotaCheckedAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateAccountStatus(
        accountId: String,
        status: AccountStatus,
        syncState: SyncState? = null,
        syncCursor: String? = null,
        markSynced: Boolean = false,
        errorMessage: String? = null,
        clearError: Boolean = false
    ): Result<Unit> {
        var path = "users/unknown/storageAccounts/$accountId"
        return try {
            val uid = requireUserId()
            val docRef = accountsCol(uid).document(accountId)
            path = docRef.path
            val payload = mutableMapOf<String, Any>(
                "status" to status.name,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (syncState != null) payload["syncState"] = syncState.name
            if (syncCursor != null) payload["syncCursor"] = syncCursor.take(512)
            if (markSynced) payload["lastSyncedAt"] = FieldValue.serverTimestamp()
            if (errorMessage != null) {
                payload["lastErrorMessage"] = errorMessage.take(1000)
            } else if (clearError) {
                payload["lastErrorMessage"] = FieldValue.delete()
            }
            docRef.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    /**
     * Non-destructive disconnect: marks account DISCONNECTED and clears primary flag while
     * preserving ALL local & cloud file/folder metadata so users never lose context.
     */
    suspend fun disconnectAccountPreservingMetadata(accountId: String, email: String): Result<Unit> {
        var path = "users/unknown/storageAccounts/$accountId"
        return try {
            val uid = requireUserId()
            val docRef = accountsCol(uid).document(accountId)
            path = docRef.path
            docRef.update(
                mapOf(
                    "status" to AccountStatus.DISCONNECTED.name,
                    "primaryAccount" to false,
                    "syncState" to SyncState.IDLE.name,
                    "lastErrorMessage" to FieldValue.delete(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            val profile = userDoc(uid).get().await()
            if (profile.getString("primaryAccountId") == accountId) {
                userDoc(uid).update(
                    mapOf(
                        "primaryAccountId" to FieldValue.delete(),
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
            }
            logAudit(
                action = "ACCOUNT_DISCONNECTED",
                severity = AuditSeverity.WARNING,
                message = "Disconnected $email.",
                accountId = accountId
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Folders & Files (Idempotent Upsert Preserving IDs) ---

    suspend fun upsertFoldersBatch(folders: List<VirtualFolderDoc>): Result<Unit> {
        if (folders.isEmpty()) return Result.success(Unit)
        var path = "users/unknown/folders"
        return try {
            val uid = requireUserId()
            path = foldersCol(uid).path
            // Fetch existing IDs once instead of N sequential reads per batch
            val existingIds = foldersCol(uid).get().await().documents.mapTo(HashSet()) { it.id }
            val uniqueFolders = folders.associateBy {
                it.id.ifBlank { deterministicDocId("fld", it.storageAccountId, it.providerFolderId) }
            }.values.toList()
            uniqueFolders.chunked(200).forEach { chunk ->
                val batch = db.batch()
                for (folder in chunk) {
                    val docId = folder.id.ifBlank { deterministicDocId("fld", folder.storageAccountId, folder.providerFolderId) }
                    val docRef = foldersCol(uid).document(docId)
                    val safeFolderPath = sanitizeVirtualPath(folder.virtualPath)
                    if (docId in existingIds) {
                        val update = mutableMapOf<String, Any>(
                            "name" to folder.name.take(512).ifBlank { "Untitled Folder" },
                            "virtualPath" to safeFolderPath,
                            "trashed" to folder.trashed,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        update["parentFolderId"] = folder.parentFolderId?.takeIf { it.isNotBlank() }?.take(128) ?: FieldValue.delete()
                        update["providerParentId"] = folder.providerParentId?.takeIf { it.isNotBlank() }?.take(256) ?: FieldValue.delete()
                        batch.update(docRef, update)
                    } else {
                        val create = mapOf<String, Any?>(
                            "userId" to uid,
                            "storageAccountId" to folder.storageAccountId,
                            "providerFolderId" to folder.providerFolderId.take(256),
                            "name" to folder.name.take(512).ifBlank { "Untitled Folder" },
                            "parentFolderId" to folder.parentFolderId?.takeIf { it.isNotBlank() }?.take(128),
                            "providerParentId" to folder.providerParentId?.takeIf { it.isNotBlank() }?.take(256),
                            "virtualPath" to safeFolderPath,
                            "trashed" to folder.trashed,
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ).filterValues { it != null }
                        batch.set(docRef, create)
                        existingIds.add(docId)
                    }
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun upsertFilesBatch(files: List<UnifiedFileDoc>): Result<Unit> {
        if (files.isEmpty()) return Result.success(Unit)
        var path = "users/unknown/files"
        return try {
            val uid = requireUserId()
            path = filesCol(uid).path
            // Fetch existing IDs once instead of N sequential reads per batch
            val existingIds = filesCol(uid).get().await().documents.mapTo(HashSet()) { it.id }
            val uniqueFiles = files.associateBy {
                it.id.ifBlank { deterministicDocId("fil", it.storageAccountId, it.providerFileId) }
            }.values.toList()
            uniqueFiles.chunked(200).forEach { chunk ->
                val batch = db.batch()
                for (file in chunk) {
                    val docId = file.id.ifBlank { deterministicDocId("fil", file.storageAccountId, file.providerFileId) }
                    val docRef = filesCol(uid).document(docId)
                    val safeVirtualPath = sanitizeVirtualPath(file.virtualPath)
                    val safeMime = sanitizeMimeType(file.mimeType)
                    val safeWebLink = sanitizeHttpsUrl(file.webViewLink)
                    val safeThumbLink = sanitizeHttpsUrl(file.thumbnailLink)
                    val safeMd5 = file.md5Checksum?.trim()?.takeIf { it.length == 32 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' } }
                    if (docId in existingIds) {
                        val update = mutableMapOf<String, Any>(
                            "name" to file.name.take(512).ifBlank { "Untitled" },
                            "mimeType" to safeMime,
                            "category" to FileCategory.fromRaw(file.category).name,
                            "sizeBytes" to file.sizeBytes.coerceAtLeast(0L),
                            "virtualPath" to safeVirtualPath,
                            "trashed" to file.trashed,
                            "driveModifiedEpochMs" to file.driveModifiedEpochMs.coerceIn(0L, MAX_EPOCH_MS),
                            "syncedAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                        update["folderId"] = file.folderId?.takeIf { it.isNotBlank() }?.take(128) ?: FieldValue.delete()
                        update["providerParentId"] = file.providerParentId?.takeIf { it.isNotBlank() }?.take(256) ?: FieldValue.delete()
                        update["webViewLink"] = safeWebLink ?: FieldValue.delete()
                        update["thumbnailLink"] = safeThumbLink ?: FieldValue.delete()
                        update["md5Checksum"] = safeMd5 ?: FieldValue.delete()
                        if (file.trashed) update["trashedAt"] = FieldValue.serverTimestamp()
                        else update["trashedAt"] = FieldValue.delete()
                        batch.update(docRef, update)
                    } else {
                        val create = mapOf<String, Any?>(
                            "userId" to uid,
                            "storageAccountId" to file.storageAccountId,
                            "providerFileId" to file.providerFileId.take(256),
                            "name" to file.name.take(512).ifBlank { "Untitled" },
                            "mimeType" to safeMime,
                            "category" to FileCategory.fromRaw(file.category).name,
                            "sizeBytes" to file.sizeBytes.coerceAtLeast(0L),
                            "folderId" to file.folderId?.takeIf { it.isNotBlank() }?.take(128),
                            "providerParentId" to file.providerParentId?.takeIf { it.isNotBlank() }?.take(256),
                            "virtualPath" to safeVirtualPath,
                            "webViewLink" to safeWebLink,
                            "thumbnailLink" to safeThumbLink,
                            "md5Checksum" to safeMd5,
                            "trashed" to file.trashed,
                            "driveModifiedEpochMs" to file.driveModifiedEpochMs.coerceIn(0L, MAX_EPOCH_MS),
                            "trashedAt" to if (file.trashed) FieldValue.serverTimestamp() else null,
                            "syncedAt" to FieldValue.serverTimestamp(),
                            "createdAt" to FieldValue.serverTimestamp(),
                            "updatedAt" to FieldValue.serverTimestamp()
                        ).filterValues { it != null }
                        batch.set(docRef, create)
                        existingIds.add(docId)
                    }
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteFileDoc(fileId: String): Result<Unit> {
        var path = "users/unknown/files/$fileId"
        return try {
            val uid = requireUserId()
            val ref = filesCol(uid).document(fileId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteFolderDoc(folderId: String): Result<Unit> {
        var path = "users/unknown/folders/$folderId"
        return try {
            val uid = requireUserId()
            val ref = foldersCol(uid).document(folderId)
            path = ref.path
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteDocsBatch(folderIds: List<String>, fileIds: List<String>): Result<Unit> {
        if (folderIds.isEmpty() && fileIds.isEmpty()) return Result.success(Unit)
        var path = "users/unknown"
        return try {
            val uid = requireUserId()
            path = userDoc(uid).path
            val refs = buildList {
                folderIds.distinct().forEach { add(foldersCol(uid).document(it)) }
                fileIds.distinct().forEach { add(filesCol(uid).document(it)) }
            }
            refs.chunked(200).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { batch.delete(it) }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun updateFileMetadata(
        fileId: String,
        name: String? = null,
        trashed: Boolean? = null,
        folderId: String? = null,
        providerParentId: String? = null,
        updateParent: Boolean = false,
        virtualPath: String? = null
    ): Result<Unit> {
        var path = "users/unknown/files/$fileId"
        return try {
            val uid = requireUserId()
            val ref = filesCol(uid).document(fileId)
            path = ref.path
            val payload = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            if (!name.isNullOrBlank()) payload["name"] = name.trim().take(512)
            if (trashed != null) {
                payload["trashed"] = trashed
                payload["trashedAt"] = if (trashed) FieldValue.serverTimestamp() else FieldValue.delete()
            }
            if (updateParent) {
                payload["folderId"] = folderId?.takeIf { it.isNotBlank() }?.take(128) ?: FieldValue.delete()
                payload["providerParentId"] = providerParentId?.takeIf { it.isNotBlank() }?.take(256) ?: FieldValue.delete()
            }
            if (!virtualPath.isNullOrBlank()) {
                payload["virtualPath"] = sanitizeVirtualPath(virtualPath)
            }
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateFolderMetadata(
        folderId: String,
        name: String? = null,
        trashed: Boolean? = null,
        parentFolderId: String? = null,
        providerParentId: String? = null,
        updateParent: Boolean = false,
        virtualPath: String? = null
    ): Result<Unit> {
        var path = "users/unknown/folders/$folderId"
        return try {
            val uid = requireUserId()
            val ref = foldersCol(uid).document(folderId)
            path = ref.path
            val payload = mutableMapOf<String, Any>("updatedAt" to FieldValue.serverTimestamp())
            if (!name.isNullOrBlank()) payload["name"] = name.trim().take(512)
            if (trashed != null) payload["trashed"] = trashed
            if (updateParent) {
                payload["parentFolderId"] = parentFolderId?.takeIf { it.isNotBlank() }?.take(128) ?: FieldValue.delete()
                payload["providerParentId"] = providerParentId?.takeIf { it.isNotBlank() }?.take(256) ?: FieldValue.delete()
            }
            if (!virtualPath.isNullOrBlank()) {
                payload["virtualPath"] = sanitizeVirtualPath(virtualPath)
            }
            ref.update(payload).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun updateVirtualPathsBatch(
        folderPaths: Map<String, String>,
        filePaths: Map<String, String>
    ): Result<Unit> {
        if (folderPaths.isEmpty() && filePaths.isEmpty()) return Result.success(Unit)
        var path = "users/unknown"
        return try {
            val uid = requireUserId()
            path = userDoc(uid).path
            val ops = mutableListOf<Pair<com.google.firebase.firestore.DocumentReference, String>>()
            folderPaths.forEach { (id, vPath) ->
                if (vPath.isNotBlank()) ops.add(foldersCol(uid).document(id) to sanitizeVirtualPath(vPath))
            }
            filePaths.forEach { (id, vPath) ->
                if (vPath.isNotBlank()) ops.add(filesCol(uid).document(id) to sanitizeVirtualPath(vPath))
            }
            ops.chunked(200).forEach { chunk ->
                val batch = db.batch()
                chunk.forEach { (ref, vPath) ->
                    batch.update(
                        ref,
                        mapOf(
                            "virtualPath" to vPath,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    )
                }
                batch.commit().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    // --- Upload Sessions ---

    suspend fun upsertUploadSession(
        session: UploadSessionDoc,
        clearError: Boolean = false
    ): Result<Unit> {
        var path = "users/unknown/uploadSessions/${session.id}"
        return try {
            val uid = requireUserId()
            require(session.id.isNotBlank()) { "Upload session ID must not be blank" }
            val ref = uploadsCol(uid).document(session.id)
            path = ref.path
            val safeTotal = session.totalBytes.coerceAtLeast(0L)
            val safeUploaded = session.uploadedBytes.coerceIn(0L, safeTotal)
            val targetStatus = UploadStatus.fromRaw(session.status)
            val safeRetries = session.retryCount.coerceIn(0L, 50L)
            val safeEmail = sanitizeEmail(session.targetAccountEmail)
            val exists = ref.get().await().exists()
            if (!exists) {
                // Always seed as QUEUED (0 bytes, 0 retries) to satisfy Firestore rules even if
                // an earlier offline/transient initial QUEUED create failed.
                val create = mapOf<String, Any?>(
                    "userId" to uid,
                    "fileName" to session.fileName.take(512).ifBlank { "upload" },
                    "mimeType" to sanitizeMimeType(session.mimeType),
                    "totalBytes" to safeTotal,
                    "uploadedBytes" to 0L,
                    "targetAccountId" to session.targetAccountId?.takeIf { it.isNotBlank() }?.take(128),
                    "targetAccountEmail" to safeEmail,
                    "targetFolderId" to session.targetFolderId?.takeIf { it.isNotBlank() }?.take(128),
                    "providerFileId" to session.providerFileId?.takeIf { it.isNotBlank() }?.take(256),
                    "status" to UploadStatus.QUEUED.name,
                    "retryCount" to 0L,
                    "dedupeKey" to session.dedupeKey.take(256).ifBlank { session.id },
                    "errorMessage" to session.errorMessage?.takeIf { it.isNotBlank() }?.take(1000),
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                ).filterValues { it != null }
                ref.set(create).await()
            }
            if (exists || targetStatus != UploadStatus.QUEUED || safeUploaded > 0L || safeRetries > 0L) {
                val update = mutableMapOf<String, Any>(
                    "uploadedBytes" to safeUploaded,
                    "status" to targetStatus.name,
                    "retryCount" to safeRetries,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                // Only write non-null reference fields so partial pause/cancel/progress updates never erase metadata
                if (!session.targetAccountId.isNullOrBlank()) update["targetAccountId"] = session.targetAccountId.take(128)
                if (safeEmail != null) update["targetAccountEmail"] = safeEmail
                if (!session.targetFolderId.isNullOrBlank()) update["targetFolderId"] = session.targetFolderId.take(128)
                if (!session.providerFileId.isNullOrBlank()) update["providerFileId"] = session.providerFileId.take(256)
                if (!session.errorMessage.isNullOrBlank()) {
                    update["errorMessage"] = session.errorMessage.take(1000)
                } else if (clearError) {
                    update["errorMessage"] = FieldValue.delete()
                }
                ref.update(update).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    // --- Audit Logs (Append-Only) ---

    suspend fun logAudit(
        action: String,
        severity: AuditSeverity,
        message: String,
        accountId: String? = null,
        fileId: String? = null
    ) {
        val uid = auth.currentUser?.uid?.takeIf { it.isNotBlank() } ?: return
        val col = auditCol(uid)
        try {
            val payload = mapOf<String, Any?>(
                "userId" to uid,
                "action" to action.take(100),
                "severity" to severity.name,
                "message" to message.take(1000),
                "accountId" to accountId?.takeIf { it.isNotBlank() }?.take(128),
                "fileId" to fileId?.takeIf { it.isNotBlank() }?.take(128),
                "createdAt" to FieldValue.serverTimestamp()
            ).filterValues { it != null }
            col.document().set(payload).await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, col.path)
        }
    }

    suspend fun clearAllAuditLogs(): Result<Unit> {
        var path = "users/unknown/auditLogs"
        return try {
            val uid = requireUserId()
            path = auditCol(uid).path
            var rounds = 0
            while (rounds < 20) {
                val snap = auditCol(uid).limit(200).get().await()
                if (snap.isEmpty) break
                val batch = db.batch()
                snap.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                if (snap.size() < 200) break
                rounds++
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    companion object {
        private const val MAX_EPOCH_MS = 4_102_444_800_000L
        private val EMAIL_REGEX = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")
        private val HTTPS_URL_REGEX = Regex("^https://[^\\s/]+(/.*)?$")
        private val MIME_TYPE_REGEX = Regex("^[a-zA-Z0-9.+\\-_]+/[a-zA-Z0-9.+\\-_]+(;.*)?$")

        internal fun sanitizeEmail(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.length !in 3..320) return null
            return trimmed.takeIf { EMAIL_REGEX.matches(it) }
        }

        internal fun sanitizeHttpsUrl(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.length !in 9..1024) return null
            return trimmed.takeIf { HTTPS_URL_REGEX.matches(it) }
        }

        internal fun sanitizeVirtualPath(raw: String): String {
            val normalized = raw.replace('\r', ' ').replace('\n', ' ').trim()
            val segments = normalized.split('/')
                .filter { it.isNotEmpty() }
                .map { if (it == "." || it == "..") "untitled" else it }
            val joined = if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
            return joined.take(2048)
        }

        internal fun sanitizeMimeType(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (trimmed.length in 3..255 && MIME_TYPE_REGEX.matches(trimmed)) {
                trimmed
            } else {
                "application/octet-stream"
            }
        }
    }
}
