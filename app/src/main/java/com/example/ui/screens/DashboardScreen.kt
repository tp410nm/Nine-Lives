package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.MAX_CONNECTED_ACCOUNTS
import com.example.data.model.StorageAccountDoc
import com.example.data.model.StoragePoolSummary
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.UploadSessionDoc
import com.example.data.model.formatBytes
import com.example.ui.components.AccountAvatar
import com.example.ui.components.AccountStatusBadge
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.InlineBanner
import com.example.ui.components.PoolAllocationBar
import com.example.ui.components.QuotaStatusBadge
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.StatusEmerald

@Composable
fun DashboardScreen(
    summary: StoragePoolSummary,
    accounts: List<StorageAccountDoc>,
    files: List<UnifiedFileDoc>,
    uploads: List<UploadSessionDoc>,
    isGuest: Boolean,
    isConnectingGoogle: Boolean,
    isSyncingAll: Boolean,
    isOAuthConfigured: Boolean,
    onConnectGoogle: () -> Unit,
    onConnectAccount: () -> Unit,
    onSyncAll: () -> Unit,
    onUploadClick: () -> Unit,
    onOpenAccountsTab: () -> Unit,
    onOpenFilesTab: () -> Unit,
    onOpenUploadsSheet: () -> Unit,
    onFileClick: (UnifiedFileDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    val recentFiles = remember(files) {
        files.filter { !it.trashed }
            .sortedByDescending { it.driveModifiedEpochMs }
            .take(5)
    }
    val activeUploadsCount = remember(uploads) {
        uploads.count { !it.uploadStatus.isTerminal }
    }
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (isGuest) {
            item {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Guest mode", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("Link Google to sync", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = onConnectGoogle,
                            enabled = !isConnectingGoogle,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("dashboard_connect_google_button")
                        ) {
                            Text(if (isConnectingGoogle) "..." else "Connect", maxLines = 1)
                        }
                    }
                }
            }
        }

        if (!isOAuthConfigured) {
            item {
                InlineBanner(
                    text = "Drive OAuth not configured.",
                    isWarning = true
                )
            }
        }

        // Combined Pool Capacity Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "Storage Pool",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${summary.readyAccounts} ready · ${summary.totalAccounts}/$MAX_CONNECTED_ACCOUNTS Drives",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(8.dp)
                        ) {
                            Text(
                                text = "${summary.verifiedAccounts} verified",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column {
                            Text(
                                text = formatBytes(summary.verifiedAvailableBytes),
                                style = MaterialTheme.typography.displaySmall,
                                fontFamily = JetBrainsMono,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Available",
                                style = MaterialTheme.typography.bodySmall,
                                color = StatusEmerald,
                                fontWeight = FontWeight.Medium
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = "${formatBytes(summary.verifiedUsedBytes)} / ${formatBytes(summary.totalVirtualCapacityBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = JetBrainsMono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Used / Total",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    PoolAllocationBar(
                        accounts = accounts,
                        totalVirtualCapacityBytes = summary.totalVirtualCapacityBytes
                    )

                    if (summary.unverifiedAccounts > 0) {
                        Text(
                            text = "${summary.unverifiedAccounts} unverified excluded",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Quick Actions Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onUploadClick,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("dashboard_upload_button")
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Upload", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onSyncAll,
                    enabled = !isSyncingAll && summary.readyAccounts > 0,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("dashboard_sync_all_button")
                ) {
                    if (isSyncingAll) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("Sync", maxLines = 1)
                }
            }
        }

        // Compact Metrics Row
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MetricTile(
                    label = "Files",
                    value = summary.totalFiles.toString(),
                    icon = Icons.AutoMirrored.Outlined.InsertDriveFile,
                    modifier = Modifier.weight(1f).clickable { onOpenFilesTab() }
                )
                MetricTile(
                    label = "Folders",
                    value = summary.totalFolders.toString(),
                    icon = Icons.Outlined.Folder,
                    modifier = Modifier.weight(1f).clickable { onOpenFilesTab() }
                )
                MetricTile(
                    label = if (activeUploadsCount > 0) "Active" else "Uploads",
                    value = if (activeUploadsCount > 0) activeUploadsCount.toString() else uploads.size.toString(),
                    icon = Icons.Outlined.CloudUpload,
                    modifier = Modifier.weight(1f).clickable { onOpenUploadsSheet() }
                )
            }
        }

        // Connected Accounts Section
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Drives", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onOpenAccountsTab) { Text("Manage") }
            }
        }

        if (accounts.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Outlined.Cloud,
                    title = "No Drives yet",
                    description = "Connect up to 9 Google Drives.",
                    action = {
                        Button(
                            onClick = onConnectAccount,
                            modifier = Modifier.height(48.dp).testTag("dashboard_connect_account_button")
                        ) {
                            Icon(Icons.Outlined.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Connect Drive")
                        }
                    }
                )
            }
        } else {
            items(accounts.take(4), key = { it.id }) { acct ->
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenAccountsTab() }
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        AccountAvatar(
                            displayName = acct.displayName,
                            avatarUrl = acct.avatarUrl,
                            accentColorHex = acct.accountColor,
                            size = 40.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    acct.googleEmail,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (acct.primaryAccount) {
                                    Spacer(Modifier.width(4.dp))
                                    Icon(
                                        Icons.Outlined.Star,
                                        contentDescription = "Primary account",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                            Text(
                                "${formatBytes(acct.quotaUsageBytes)} / ${formatBytes(acct.quotaLimitBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = JetBrainsMono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            AccountStatusBadge(acct.accountStatus)
                            QuotaStatusBadge(acct.resolvedQuotaStatus)
                        }
                    }
                }
            }
        }

        // Recent Files Preview
        if (recentFiles.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Recent Activity", style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onOpenFilesTab) { Text("View all") }
                }
            }
            item {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        recentFiles.forEachIndexed { idx, file ->
                            val acct = accountsById[file.storageAccountId]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onFileClick(file) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.InsertDriveFile,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        file.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${acct?.googleEmail ?: "Account"} · ${formatBytes(file.sizeBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (idx < recentFiles.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontFamily = JetBrainsMono, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
