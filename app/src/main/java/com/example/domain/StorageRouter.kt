package com.example.domain

import com.example.data.model.AccountStatus
import com.example.data.model.QuotaStatus
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.StoragePoolSummary
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc

sealed class RoutingResult {
    data class Selected(
        val account: StorageAccountDoc,
        val reason: String
    ) : RoutingResult()

    data class Rejected(
        val reason: String,
        val requiresReauthCount: Int = 0,
        val unverifiedQuotaCount: Int = 0,
        val maxSingleAccountFreeBytes: Long = 0L
    ) : RoutingResult()
}

/**
 * Quota-verified storage router for Nine Lives.
 *
 * Guarantees:
 * - Never treats unknown/zero quota as infinite free space.
 * - Never selects disconnected, needs-reauth, rate-limited, error, or full accounts.
 * - Respects explicit manual selection and verifies available capacity on that account.
 * - Distinguishes verified total virtual capacity from actual available capacity.
 */
object StorageRouter {

    fun selectAccount(
        accounts: List<StorageAccountDoc>,
        fileSizeBytes: Long,
        strategy: RoutingStrategy,
        manualAccountId: String? = null,
        primaryAccountId: String? = null
    ): RoutingResult {
        if (accounts.isEmpty()) {
            return RoutingResult.Rejected("No Google Drive accounts connected. Connect an account first.")
        }

        if (strategy == RoutingStrategy.MANUAL || !manualAccountId.isNullOrBlank()) {
            val targetId = manualAccountId
                ?: return RoutingResult.Rejected("Manual routing requires selecting a destination account.")
            val target = accounts.firstOrNull { it.id == targetId }
                ?: return RoutingResult.Rejected("Selected destination account was not found.")
            return validateSingleAccount(target, fileSizeBytes, isManual = true)
        }

        val healthyAccounts = accounts.filter { it.accountStatus == AccountStatus.READY }
        val needsReauthCount = accounts.count { it.accountStatus == AccountStatus.NEEDS_REAUTH }
        val unverifiedCount = healthyAccounts.count { !it.resolvedQuotaStatus.isQuotaKnown }

        if (healthyAccounts.isEmpty()) {
            return RoutingResult.Rejected(
                reason = if (needsReauthCount > 0) {
                    "$needsReauthCount Drive(s) need re-auth."
                } else {
                    "No ready Drives."
                },
                requiresReauthCount = needsReauthCount
            )
        }

        val knownHealthy = healthyAccounts.filter {
            it.resolvedQuotaStatus.isQuotaKnown && it.quotaLimitBytes > 0L
        }
        if (knownHealthy.isEmpty()) {
            return RoutingResult.Rejected(
                reason = "Refresh Drive quota first.",
                unverifiedQuotaCount = unverifiedCount
            )
        }

        val fitting = knownHealthy.filter {
            it.resolvedQuotaStatus == QuotaStatus.VERIFIED &&
                it.availableBytes >= fileSizeBytes.coerceAtLeast(1L)
        }
        if (fitting.isEmpty()) {
            val maxFree = knownHealthy.maxOfOrNull { it.availableBytes } ?: 0L
            return RoutingResult.Rejected(
                reason = "Too large (max ${com.example.data.model.formatBytes(maxFree)} free).",
                unverifiedQuotaCount = unverifiedCount,
                maxSingleAccountFreeBytes = maxFree
            )
        }

        return when (strategy) {
            RoutingStrategy.MOST_FREE_SPACE -> {
                val chosen = fitting.maxByOrNull { it.availableBytes }!!
                RoutingResult.Selected(
                    account = chosen,
                    reason = "Most free (${com.example.data.model.formatBytes(chosen.availableBytes)})."
                )
            }
            RoutingStrategy.LEAST_USED -> {
                val chosen = fitting.minByOrNull { it.usageFraction }!!
                val pct = (chosen.usageFraction * 100f).toInt()
                RoutingResult.Selected(
                    account = chosen,
                    reason = "Least used ($pct%)."
                )
            }
            RoutingStrategy.AUTOMATIC, RoutingStrategy.MANUAL -> {
                val preferredPrimary = if (!primaryAccountId.isNullOrBlank()) {
                    fitting.firstOrNull { it.id == primaryAccountId }
                } else {
                    fitting.firstOrNull { it.primaryAccount }
                }
                // Prefer primary account when it stays under 85% utilized after this upload
                if (preferredPrimary != null && preferredPrimary.quotaLimitBytes > 0L) {
                    val projectedFraction = (preferredPrimary.quotaUsageBytes.toDouble() + fileSizeBytes.coerceAtLeast(0L).toDouble()) /
                        preferredPrimary.quotaLimitBytes.toDouble()
                    if (projectedFraction <= 0.85) {
                        return RoutingResult.Selected(
                            account = preferredPrimary,
                            reason = "Primary Drive."
                        )
                    }
                }
                // Weighted balance: 65% remaining free ratio + 35% absolute remaining share
                val maxAvailable = fitting.maxOf { it.availableBytes }.coerceAtLeast(1L).toDouble()
                val chosen = fitting.maxByOrNull { acct ->
                    val freeRatio = 1.0 - acct.usageFraction.toDouble()
                    val relativeHeadroom = acct.availableBytes.toDouble() / maxAvailable
                    (freeRatio * 0.65) + (relativeHeadroom * 0.35)
                }!!
                RoutingResult.Selected(
                    account = chosen,
                    reason = "Balanced (${com.example.data.model.formatBytes(chosen.availableBytes)} free)."
                )
            }
        }
    }

    private fun validateSingleAccount(
        account: StorageAccountDoc,
        fileSizeBytes: Long,
        isManual: Boolean
    ): RoutingResult {
        return when {
            account.accountStatus == AccountStatus.DISCONNECTED ->
                RoutingResult.Rejected("${account.googleEmail} disconnected.")
            account.accountStatus == AccountStatus.NEEDS_REAUTH ->
                RoutingResult.Rejected("${account.googleEmail} needs re-auth.", requiresReauthCount = 1)
            account.accountStatus != AccountStatus.READY ->
                RoutingResult.Rejected("${account.googleEmail} unavailable (${account.accountStatus.label}).")
            !account.resolvedQuotaStatus.isQuotaKnown || account.quotaLimitBytes <= 0L ->
                RoutingResult.Rejected(
                    "Refresh quota for ${account.googleEmail}.",
                    unverifiedQuotaCount = 1
                )
            account.resolvedQuotaStatus == QuotaStatus.FULL ||
                account.availableBytes < fileSizeBytes.coerceAtLeast(1L) ->
                RoutingResult.Rejected(
                    "Insufficient space (${com.example.data.model.formatBytes(account.availableBytes)} free).",
                    maxSingleAccountFreeBytes = account.availableBytes
                )
            else ->
                RoutingResult.Selected(
                    account = account,
                    reason = if (isManual) "Manual Drive." else "Verified Drive."
                )
        }
    }

    fun computePoolSummary(
        accounts: List<StorageAccountDoc>,
        files: List<UnifiedFileDoc>,
        folders: List<VirtualFolderDoc>
    ): StoragePoolSummary {
        val activeAccounts = accounts.filter { it.accountStatus != AccountStatus.DISCONNECTED }
        val knownAccounts = activeAccounts.filter {
            it.resolvedQuotaStatus.isQuotaKnown && it.quotaLimitBytes > 0L
        }
        val activeFiles = files.filter { !it.trashed }
        val activeFolders = folders.filter { !it.trashed }
        val trashedCount = files.count { it.trashed } + folders.count { it.trashed }

        return StoragePoolSummary(
            totalAccounts = accounts.size,
            readyAccounts = accounts.count { it.accountStatus == AccountStatus.READY },
            verifiedAccounts = knownAccounts.size,
            unverifiedAccounts = activeAccounts.count { !it.resolvedQuotaStatus.isQuotaKnown },
            needsReauthAccounts = accounts.count { it.accountStatus == AccountStatus.NEEDS_REAUTH },
            disconnectedAccounts = accounts.count { it.accountStatus == AccountStatus.DISCONNECTED },
            totalVirtualCapacityBytes = knownAccounts.sumOf { it.quotaLimitBytes },
            verifiedUsedBytes = knownAccounts.sumOf { it.quotaUsageBytes },
            verifiedAvailableBytes = knownAccounts.sumOf { it.availableBytes },
            totalFiles = activeFiles.size,
            totalFolders = activeFolders.size,
            trashedItems = trashedCount
        )
    }
}
