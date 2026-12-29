package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NineLivesDao {
    @Query("SELECT * FROM account_sync_state WHERE userId = :userId AND accountId = :accountId LIMIT 1")
    suspend fun getSyncState(userId: String, accountId: String): LocalSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: LocalSyncStateEntity)

    @Query("DELETE FROM account_sync_state WHERE userId = :userId AND accountId = :accountId")
    suspend fun deleteSyncState(userId: String, accountId: String)

    @Query("SELECT * FROM local_upload_sessions WHERE userId = :userId ORDER BY updatedAtEpochMs DESC")
    fun observeUploads(userId: String): Flow<List<LocalUploadEntity>>

    @Query("SELECT * FROM local_upload_sessions WHERE sessionId = :sessionId LIMIT 1")
    suspend fun getUpload(sessionId: String): LocalUploadEntity?

    @Query("SELECT * FROM local_upload_sessions WHERE userId = :userId AND dedupeKey = :dedupeKey AND status IN ('QUEUED', 'ROUTING', 'UPLOADING', 'PAUSED') LIMIT 1")
    suspend fun findActiveDuplicateUpload(userId: String, dedupeKey: String): LocalUploadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUpload(upload: LocalUploadEntity)

    @Query("DELETE FROM local_upload_sessions WHERE sessionId = :sessionId")
    suspend fun deleteUpload(sessionId: String)
}
