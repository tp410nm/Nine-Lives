package com.example.data.model

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

const val MAX_CONNECTED_ACCOUNTS = 9
const val DRIVE_FOLDER_MIME = "application/vnd.google-apps.folder"

enum class RoutingStrategy(val label: String, val description: String) {
    AUTOMATIC("Automatic (Balanced)", "Prefers primary account when healthy, then balances across verified free capacity."),
    MOST_FREE_SPACE("Most Free Space", "Always selects the connected account with the largest verified remaining bytes."),
    LEAST_USED("Least Used", "Spreads files to the account with the lowest utilization percentage."),
    MANUAL("Manual Selection", "Requires choosing a target Google Drive account for each upload.");

    companion object {
        fun fromRaw(raw: String?): RoutingStrategy =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AUTOMATIC
    }
}

enum class AccountStatus(val label: String) {
    READY("Ready"),
    NEEDS_REAUTH("Re-auth Needed"),
    DISCONNECTED("Disconnected"),
    RATE_LIMITED("Rate Limited"),
    ERROR("Error");

    companion object {
        fun fromRaw(raw: String?): AccountStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: ERROR
    }
}

enum class QuotaStatus(val label: String) {
    VERIFIED("Verified"),
    UNKNOWN("Unverified"),
    UNAVAILABLE("Unavailable"),
    FULL("Full");

    companion object {
        fun fromRaw(raw: String?): QuotaStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class SyncState(val label: String) {
    IDLE("Idle"),
    SYNCING("Syncing"),
    SYNCED("Synced"),
    ERROR("Sync Error");

    companion object {
        fun fromRaw(raw: String?): SyncState =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: IDLE
    }
}

enum class FileCategory(val label: String) {
    DOCUMENT("Docs"),
    SPREADSHEET("Sheets"),
    PRESENTATION("Slides"),
    PDF("PDFs"),
    IMAGE("Images"),
    VIDEO("Video"),
    AUDIO("Audio"),
    ARCHIVE("Archives"),
    OTHER("Other");

    companion object {
        fun fromRaw(raw: String?): FileCategory =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OTHER
    }
}

enum class UploadStatus(val label: String) {
    QUEUED("Queued"),
    ROUTING("Routing"),
    UPLOADING("Uploading"),
    PAUSED("Paused"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED

    companion object {
        fun fromRaw(raw: String?): UploadStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: QUEUED
    }
}

enum class AuditSeverity(val label: String) {
    INFO("Info"),
    WARNING("Warning"),
    ERROR("Error");

    companion object {
        fun fromRaw(raw: String?): AuditSeverity =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: INFO
    }
}

enum class FileSortOption(val label: String) {
    MODIFIED_DESC("Newest Modified"),
    NAME_ASC("Name (A–Z)"),
    NAME_DESC("Name (Z–A)"),
    SIZE_DESC("Largest First"),
    SIZE_ASC("Smallest First")
}

@Keep
@IgnoreExtraProperties
data class UserProfileDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val email: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    val primaryAccountId: String? = null,
    val routingStrategy: String = RoutingStrategy.AUTOMATIC.name,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val strategy: RoutingStrategy get() = RoutingStrategy.fromRaw(routingStrategy)
}

@Keep
@IgnoreExtraProperties
data class StorageAccountDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val googleEmail: String = "",
    val displayName: String = "",
    val avatarUrl: String? = null,
    val accountColor: String = "#2563EB",
    val status: String = AccountStatus.READY.name,
    val quotaStatus: String = QuotaStatus.UNKNOWN.name,
    val quotaLimitBytes: Long = 0L,
    val quotaUsageBytes: Long = 0L,
    val availableBytes: Long = 0L,
    val syncState: String = SyncState.IDLE.name,
    val syncCursor: String? = null,
    val primaryAccount: Boolean = false,
    val lastErrorMessage: String? = null,
    val lastSyncedAt: Timestamp? = null,
    val lastQuotaCheckedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val accountStatus: AccountStatus get() = AccountStatus.fromRaw(status)
    val resolvedQuotaStatus: QuotaStatus get() = QuotaStatus.fromRaw(quotaStatus)
    val resolvedSyncState: SyncState get() = SyncState.fromRaw(syncState)
    val usageFraction: Float
        get() = if (resolvedQuotaStatus == QuotaStatus.VERIFIED && quotaLimitBytes > 0L) {
            (quotaUsageBytes.toDouble() / quotaLimitBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
        } else 0f
}

@Keep
@IgnoreExtraProperties
data class VirtualFolderDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val storageAccountId: String = "",
    val providerFolderId: String = "",
    val name: String = "",
    val parentFolderId: String? = null,
    val providerParentId: String? = null,
    val virtualPath: String = "/",
    val trashed: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UnifiedFileDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val storageAccountId: String = "",
    val providerFileId: String = "",
    val name: String = "",
    val mimeType: String = "application/octet-stream",
    val category: String = FileCategory.OTHER.name,
    val sizeBytes: Long = 0L,
    val folderId: String? = null,
    val providerParentId: String? = null,
    val virtualPath: String = "/",
    val webViewLink: String? = null,
    val thumbnailLink: String? = null,
    val md5Checksum: String? = null,
    val trashed: Boolean = false,
    val driveModifiedEpochMs: Long = 0L,
    val trashedAt: Timestamp? = null,
    val syncedAt: Timestamp? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val fileCategory: FileCategory get() = FileCategory.fromRaw(category)
}

@Keep
@IgnoreExtraProperties
data class UploadSessionDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val fileName: String = "",
    val mimeType: String = "application/octet-stream",
    val totalBytes: Long = 0L,
    val uploadedBytes: Long = 0L,
    val targetAccountId: String? = null,
    val targetAccountEmail: String? = null,
    val targetFolderId: String? = null,
    val providerFileId: String? = null,
    val status: String = UploadStatus.QUEUED.name,
    val retryCount: Long = 0L,
    val dedupeKey: String = "",
    val errorMessage: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    val uploadStatus: UploadStatus get() = UploadStatus.fromRaw(status)
    val progressFraction: Float
        get() = if (totalBytes > 0L) (uploadedBytes.toDouble() / totalBytes.toDouble()).coerceIn(0.0, 1.0).toFloat() else 0f
}

@Keep
@IgnoreExtraProperties
data class AuditLogDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val action: String = "",
    val severity: String = AuditSeverity.INFO.name,
    val message: String = "",
    val accountId: String? = null,
    val fileId: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
) {
    val auditSeverity: AuditSeverity get() = AuditSeverity.fromRaw(severity)
}

data class StoragePoolSummary(
    val totalAccounts: Int = 0,
    val readyAccounts: Int = 0,
    val verifiedAccounts: Int = 0,
    val unverifiedAccounts: Int = 0,
    val needsReauthAccounts: Int = 0,
    val disconnectedAccounts: Int = 0,
    val totalVirtualCapacityBytes: Long = 0L,
    val verifiedUsedBytes: Long = 0L,
    val verifiedAvailableBytes: Long = 0L,
    val totalFiles: Int = 0,
    val totalFolders: Int = 0,
    val trashedItems: Int = 0
) {
    val overallUsageFraction: Float
        get() = if (totalVirtualCapacityBytes > 0L) {
            (verifiedUsedBytes.toDouble() / totalVirtualCapacityBytes.toDouble()).coerceIn(0.0, 1.0).toFloat()
        } else 0f
}

data class OAuthTokens(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtEpochMs: Long,
    val scope: String? = null
) {
    fun isExpiredOrExpiringSoon(bufferMs: Long = 120_000L): Boolean =
        System.currentTimeMillis() + bufferMs >= expiresAtEpochMs
}

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB", "PB")
    val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt().coerceIn(0, units.lastIndex)
    val value = bytes / 1024.0.pow(digitGroups.toDouble())
    return if (digitGroups == 0) {
        "${bytes} B"
    } else {
        String.format(Locale.US, "%.2f %s", value, units[digitGroups])
    }
}

fun categorizeMimeType(mimeType: String, fileName: String = ""): FileCategory {
    val lowerMime = mimeType.lowercase(Locale.US)
    val lowerName = fileName.lowercase(Locale.US)
    return when {
        lowerMime.startsWith("image/") -> FileCategory.IMAGE
        lowerMime.startsWith("video/") -> FileCategory.VIDEO
        lowerMime.startsWith("audio/") -> FileCategory.AUDIO
        lowerMime == "application/pdf" || lowerName.endsWith(".pdf") -> FileCategory.PDF
        lowerMime.contains("spreadsheet") || lowerMime.contains("excel") || lowerName.endsWith(".csv") || lowerName.endsWith(".xlsx") -> FileCategory.SPREADSHEET
        lowerMime.contains("presentation") || lowerMime.contains("powerpoint") || lowerName.endsWith(".pptx") -> FileCategory.PRESENTATION
        lowerMime.contains("document") || lowerMime.contains("word") || lowerMime.startsWith("text/") || lowerName.endsWith(".docx") || lowerName.endsWith(".md") -> FileCategory.DOCUMENT
        lowerMime.contains("zip") || lowerMime.contains("tar") || lowerMime.contains("gzip") || lowerMime.contains("rar") || lowerMime.contains("7z") -> FileCategory.ARCHIVE
        else -> FileCategory.OTHER
    }
}

/**
 * Produces a deterministic, Firestore-safe ID (`^[a-zA-Z0-9_-]+$`) so repeated syncs
 * always upsert the same record instead of creating duplicates or wiping existing IDs.
 */
fun deterministicDocId(prefix: String, vararg parts: String): String {
    val md = MessageDigest.getInstance("SHA-256")
    val joined = parts.joinToString("::")
    val hash = md.digest(joined.toByteArray(Charsets.UTF_8))
        .take(20)
        .joinToString("") { "%02x".format(it) }
    return "${prefix}_$hash"
}
