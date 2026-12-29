package com.example

import com.example.data.model.AccountStatus
import com.example.data.model.QuotaStatus
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.domain.RoutingResult
import com.example.domain.StorageRouter
import com.example.domain.VirtualPathReconstructor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NineLivesDomainTest {

    private fun account(
        id: String,
        email: String,
        status: AccountStatus = AccountStatus.READY,
        quotaStatus: QuotaStatus = QuotaStatus.VERIFIED,
        limit: Long = 15_000L,
        used: Long = 5_000L,
        primary: Boolean = false
    ) = StorageAccountDoc(
        id = id,
        userId = "u1",
        googleEmail = email,
        displayName = email.substringBefore("@"),
        status = status.name,
        quotaStatus = quotaStatus.name,
        quotaLimitBytes = limit,
        quotaUsageBytes = used,
        availableBytes = (limit - used).coerceAtLeast(0L),
        primaryAccount = primary
    )

    @Test
    fun storageRouter_neverTreatsUnknownQuotaAsInfinite() {
        val accounts = listOf(
            account("a1", "unknown@gmail.com", quotaStatus = QuotaStatus.UNKNOWN, limit = 0L, used = 0L)
        )
        val result = StorageRouter.selectAccount(accounts, 1024L, RoutingStrategy.AUTOMATIC)
        assertTrue(result is RoutingResult.Rejected)
        assertEquals(1, (result as RoutingResult.Rejected).unverifiedQuotaCount)
    }

    @Test
    fun storageRouter_excludesDisconnectedAndNeedsReauth() {
        val accounts = listOf(
            account("a1", "disc@gmail.com", status = AccountStatus.DISCONNECTED, limit = 100_000L, used = 0L),
            account("a2", "reauth@gmail.com", status = AccountStatus.NEEDS_REAUTH, limit = 100_000L, used = 0L),
            account("a3", "ready@gmail.com", status = AccountStatus.READY, limit = 10_000L, used = 2_000L)
        )
        val result = StorageRouter.selectAccount(accounts, 1_000L, RoutingStrategy.MOST_FREE_SPACE)
        assertTrue(result is RoutingResult.Selected)
        assertEquals("a3", (result as RoutingResult.Selected).account.id)
    }

    @Test
    fun storageRouter_rejectsWhenFileExceedsSingleAccountQuota() {
        val accounts = listOf(
            account("a1", "one@gmail.com", limit = 10_000L, used = 6_000L), // 4,000 free
            account("a2", "two@gmail.com", limit = 10_000L, used = 7_000L)  // 3,000 free
        )
        val result = StorageRouter.selectAccount(accounts, 5_000L, RoutingStrategy.AUTOMATIC)
        assertTrue(result is RoutingResult.Rejected)
        assertEquals(4_000L, (result as RoutingResult.Rejected).maxSingleAccountFreeBytes)
    }

    @Test
    fun storageRouter_mostFreeSpaceAndLeastUsedPickExpectedAccount() {
        val accounts = listOf(
            account("a1", "big@gmail.com", limit = 100_000L, used = 50_000L), // 50k free, 50% used
            account("a2", "light@gmail.com", limit = 20_000L, used = 2_000L)  // 18k free, 10% used
        )
        val mostFree = StorageRouter.selectAccount(accounts, 1_000L, RoutingStrategy.MOST_FREE_SPACE)
        assertEquals("a1", (mostFree as RoutingResult.Selected).account.id)

        val leastUsed = StorageRouter.selectAccount(accounts, 1_000L, RoutingStrategy.LEAST_USED)
        assertEquals("a2", (leastUsed as RoutingResult.Selected).account.id)
    }

    @Test
    fun poolSummary_distinguishesVerifiedFromUnverifiedCapacity() {
        val accounts = listOf(
            account("a1", "verified@gmail.com", limit = 15_000L, used = 5_000L),
            account("a2", "unknown@gmail.com", quotaStatus = QuotaStatus.UNKNOWN, limit = 0L, used = 0L),
            account("a3", "disconnected@gmail.com", status = AccountStatus.DISCONNECTED, limit = 15_000L, used = 1_000L)
        )
        val files = listOf(
            UnifiedFileDoc(id = "f1", trashed = false),
            UnifiedFileDoc(id = "f2", trashed = true)
        )
        val summary = StorageRouter.computePoolSummary(accounts, files, emptyList())
        assertEquals(3, summary.totalAccounts)
        assertEquals(1, summary.readyAccounts.let { if (it > 0) summary.verifiedAccounts else 0 })
        assertEquals(1, summary.unverifiedAccounts)
        assertEquals(1, summary.disconnectedAccounts)
        assertEquals(15_000L, summary.totalVirtualCapacityBytes)
        assertEquals(10_000L, summary.verifiedAvailableBytes)
        assertEquals(1, summary.totalFiles)
        assertEquals(1, summary.trashedItems)
    }

    @Test
    fun virtualPathReconstructor_buildsNestedPathsAndHandlesCycles() {
        val root = VirtualFolderDoc(id = "fld_root", storageAccountId = "a1", providerFolderId = "p1", name = "Projects", providerParentId = null)
        val child = VirtualFolderDoc(id = "fld_child", storageAccountId = "a1", providerFolderId = "p2", name = "NineLives", providerParentId = "p1")
        val cycleA = VirtualFolderDoc(id = "fld_ca", storageAccountId = "a1", providerFolderId = "c1", name = "CycleA", providerParentId = "c2")
        val cycleB = VirtualFolderDoc(id = "fld_cb", storageAccountId = "a1", providerFolderId = "c2", name = "CycleB", providerParentId = "c1")

        val paths = VirtualPathReconstructor.buildFolderPaths(listOf(root, child, cycleA, cycleB))
        assertEquals("/Projects", paths["p1"])
        assertEquals("/Projects/NineLives", paths["p2"])
        assertEquals("/Projects/NineLives/spec.pdf", VirtualPathReconstructor.buildFilePath("spec.pdf", "p2", paths))
        assertTrue(paths["c1"]!!.startsWith("/"))
        assertTrue(paths["c2"]!!.startsWith("/"))
    }
}
