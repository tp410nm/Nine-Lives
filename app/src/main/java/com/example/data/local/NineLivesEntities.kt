package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Local SQLite cache for sync cursors, offline reads, and resumable upload session state.
 * Deliberately avoids ON DELETE CASCADE from storage accounts to files/folders so
 * disconnecting or refreshing an account can never unexpectedly wipe local metadata.
 */
@Entity(
    tableName = "account_sync_state",
    indices = [Index(value = ["userId", "accountId"], unique = true)]
)
data class LocalSyncStateEntity(
    @PrimaryKey val accountId: String,
    val userId: String,
    val changesPageToken: String? = null,
    val lastFullSyncEpochMs: Long = 0L,
    val lastIncrementalSyncEpochMs: Long = 0L,
    val lastError: String? = null
)

@Entity(
    tableName = "local_upload_sessions",
    indices = [Index(value = ["userId", "dedupeKey"])]
)
data class LocalUploadEntity(
    @PrimaryKey val sessionId: String,
    val userId: String,
    val contentUri: String,
    val fileName: String,
    val mimeType: String,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val targetAccountId: String?,
    val targetFolderId: String?,
    val targetProviderFolderId: String?,
    val resumableUploadUrl: String?,
    val status: String,
    val retryCount: Int,
    val dedupeKey: String,
    val errorMessage: String?,
    val updatedAtEpochMs: Long
)
