package com.example

import com.example.data.model.AccountStatus
import com.example.data.model.QuotaStatus
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.categorizeMimeType
import com.example.data.model.deterministicDocId
import com.example.data.model.FileCategory
import com.example.data.network.GoogleOAuthManager
import com.example.data.upload.UploadManager
import com.example.domain.RoutingResult
import com.example.domain.StorageRouter
import com.example.domain.VirtualPathReconstructor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
    fun storageRouter_prefersExplicitPrimaryAccountIdOverStaleFlag() {
        val accounts = listOf(
            account("a1", "stale@gmail.com", limit = 100_000L, used = 10_000L, primary = true),
            account("a2", "actual@gmail.com", limit = 100_000L, used = 20_000L, primary = false)
        )
        val chosen = StorageRouter.selectAccount(
            accounts = accounts,
            fileSizeBytes = 1_000L,
            strategy = RoutingStrategy.AUTOMATIC,
            primaryAccountId = "a2"
        )
        assertTrue(chosen is RoutingResult.Selected)
        assertEquals("a2", (chosen as RoutingResult.Selected).account.id)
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
    fun poolSummary_and_usageFraction_countFullAccountsAsKnownAndExcludeFromRouting() {
        val full = account("a1", "full@gmail.com", quotaStatus = QuotaStatus.FULL, limit = 15_000L, used = 15_000L)
        val healthy = account("a2", "ok@gmail.com", quotaStatus = QuotaStatus.VERIFIED, limit = 15_000L, used = 5_000L)
        assertEquals(1.0f, full.usageFraction, 0.001f)

        val summary = StorageRouter.computePoolSummary(listOf(full, healthy), emptyList(), emptyList())
        assertEquals(2, summary.verifiedAccounts)
        assertEquals(0, summary.unverifiedAccounts)
        assertEquals(30_000L, summary.totalVirtualCapacityBytes)
        assertEquals(20_000L, summary.verifiedUsedBytes)
        assertEquals(10_000L, summary.verifiedAvailableBytes)

        val routed = StorageRouter.selectAccount(listOf(full), 100L, RoutingStrategy.AUTOMATIC)
        assertTrue(routed is RoutingResult.Rejected)

        val manualFull = StorageRouter.selectAccount(listOf(full), 100L, RoutingStrategy.MANUAL, manualAccountId = "a1")
        assertTrue(manualFull is RoutingResult.Rejected)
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
        assertEquals("a_b", VirtualPathReconstructor.sanitizeSegment(" a/b "))
        assertEquals("a b", VirtualPathReconstructor.sanitizeSegment("a\r\nb"))
        assertEquals("untitled", VirtualPathReconstructor.sanitizeSegment(".."))
        assertEquals("untitled", VirtualPathReconstructor.sanitizeSegment("."))
        assertEquals("untitled", VirtualPathReconstructor.sanitizeSegment("   "))
        assertTrue(paths["c1"]!!.startsWith("/"))
        assertTrue(paths["c2"]!!.startsWith("/"))
    }

    @Test
    fun uploadManager_parseRangeEndHandlesValidAndMissingHeaders() {
        assertEquals(1048575L, UploadManager.parseRangeEnd("bytes=0-1048575"))
        assertEquals(511L, UploadManager.parseRangeEnd("bytes=0-511 "))
        assertNull(UploadManager.parseRangeEnd(null))
        assertNull(UploadManager.parseRangeEnd(""))
        assertNull(UploadManager.parseRangeEnd("bytes=invalid"))
    }

    @Test
    fun oauth_parseErrorExtractsFieldsSafely() {
        val (code, desc) = GoogleOAuthManager.parseOAuthError("""{"error":"invalid_grant","error_description":"Token revoked."}""")
        assertEquals("invalid_grant", code)
        assertEquals("Token revoked.", desc)

        val (emptyCode, emptyDesc) = GoogleOAuthManager.parseOAuthError("not-json")
        assertNull(emptyCode)
        assertNull(emptyDesc)
    }

    @Test
    fun models_deterministicDocIdAndCategorization() {
        val id1 = deterministicDocId("upl", "u1", "a.txt", "10", "auto", "root")
        val id2 = deterministicDocId("upl", "u1", "a.txt", "10", "auto", "fld_1")
        assertNotEquals(id1, id2)
        assertEquals(FileCategory.PDF, categorizeMimeType("application/pdf", "doc.pdf"))
        assertEquals(FileCategory.IMAGE, categorizeMimeType("image/png", "photo.png"))
        assertEquals(FileCategory.DOCUMENT, categorizeMimeType("text/plain", "notes.txt"))
    }
}
