package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.AccountStatus
import com.example.data.model.MAX_CONNECTED_ACCOUNTS
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UserProfileDoc
import com.example.data.model.formatBytes
import com.example.ui.components.AccountAvatar
import com.example.ui.components.AccountStatusBadge
import com.example.ui.components.EmptyStateCard
import com.example.ui.components.InlineBanner
import com.example.ui.components.QuotaStatusBadge
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.parseHexColor

@Composable
fun StorageManagementScreen(
    profile: UserProfileDoc?,
    accounts: List<StorageAccountDoc>,
    syncingAccountIds: Set<String>,
    isOAuthConfigured: Boolean,
    hasStoredTokens: (String) -> Boolean,
    onConnectNewAccount: () -> Unit,
    onReconnectAccount: (StorageAccountDoc) -> Unit,
    onSyncAccount: (StorageAccountDoc) -> Unit,
    onRefreshQuota: (StorageAccountDoc) -> Unit,
    onSetPrimaryAccount: (String?) -> Unit,
    onDisconnectClick: (StorageAccountDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Storage Accounts", style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "${accounts.size} of $MAX_CONNECTED_ACCOUNTS independent Google Drive accounts",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = onConnectNewAccount,
                    enabled = accounts.size < MAX_CONNECTED_ACCOUNTS,
                    modifier = Modifier.height(48.dp).testTag("connect_drive_account_button")
                ) {
                    Icon(Icons.Outlined.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Connect")
                }
            }
        }

        if (!isOAuthConfigured) {
            item {
                InlineBanner(
                    text = "OAuth Client ID missing. Add GOOGLE_DRIVE_OAUTH_CLIENT_ID in the AI Studio Secrets panel with redirect URI com.aistudio.ninelives.kqvxmz:/oauth2redirect and enable Google Drive API v3.",
                    isWarning = true
                )
            }
        }

        if (accounts.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Outlined.Cloud,
                    title = "Ready for your first Google Drive",
                    description = "Each connected account uses independent OAuth 2.0 PKCE credentials stored in your device's AES-256-GCM Android Keystore vault.",
                    action = {
                        Button(onClick = onConnectNewAccount, modifier = Modifier.height(48.dp)) {
                            Text("Connect Google Drive")
                        }
                    }
                )
            }
        } else {
            items(accounts, key = { it.id }) { acct ->
                val isPrimary = acct.primaryAccount || profile?.primaryAccountId == acct.id
                val isSyncing = acct.id in syncingAccountIds
                val hasTokens = hasStoredTokens(acct.id)
                val needsReconnect = acct.accountStatus == AccountStatus.DISCONNECTED ||
                    acct.accountStatus == AccountStatus.NEEDS_REAUTH ||
                    !hasTokens

                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (isPrimary) 1.5.dp else 1.dp,
                        color = if (isPrimary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AccountAvatar(
                                displayName = acct.displayName,
                                avatarUrl = acct.avatarUrl,
                                accentColorHex = acct.accountColor,
                                size = 44.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    acct.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    acct.googleEmail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            AccountStatusBadge(acct.accountStatus)
                        }

                        // Quota Progress
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "${formatBytes(acct.quotaUsageBytes)} used of ${formatBytes(acct.quotaLimitBytes)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = JetBrainsMono
                                )
                                QuotaStatusBadge(acct.resolvedQuotaStatus)
                            }
                            LinearProgressIndicator(
                                progress = { acct.usageFraction },
                                color = parseHexColor(acct.accountColor),
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(4.dp))
                            )
                            Text(
                                "Available: ${formatBytes(acct.availableBytes)} · Sync: ${acct.resolvedSyncState.label}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        if (!acct.lastErrorMessage.isNullOrBlank()) {
                            InlineBanner(text = acct.lastErrorMessage, isError = true)
                        }

                        if (!hasTokens && acct.accountStatus == AccountStatus.READY) {
                            InlineBanner(
                                text = "Encrypted tokens are not present on this device. Reconnect to sync or upload from this device.",
                                isWarning = true
                            )
                        }

                        // Action Buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (needsReconnect) {
                                Button(
                                    onClick = { onReconnectAccount(acct) },
                                    modifier = Modifier.weight(1f).height(48.dp)
                                ) {
                                    Text("Reconnect")
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSyncAccount(acct) },
                                    enabled = !isSyncing,
                                    modifier = Modifier.weight(1f).height(48.dp)
                                ) {
                                    if (isSyncing) {
                                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Outlined.CloudSync, contentDescription = null, modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    Text("Sync")
                                }
                                OutlinedButton(
                                    onClick = { onRefreshQuota(acct) },
                                    modifier = Modifier.weight(1f).height(48.dp)
                                ) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Quota")
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { onSetPrimaryAccount(if (isPrimary) null else acct.id) },
                                enabled = acct.accountStatus == AccountStatus.READY
                            ) {
                                Icon(
                                    if (isPrimary) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (isPrimary) "Primary Account" else "Set Primary")
                            }
                            if (acct.accountStatus != AccountStatus.DISCONNECTED) {
                                TextButton(onClick = { onDisconnectClick(acct) }) {
                                    Icon(
                                        Icons.Outlined.LinkOff,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Disconnect", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
