package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.AuditLogDoc
import com.example.data.model.AuditSeverity
import com.example.data.model.RoutingStrategy
import com.example.data.model.UserProfileDoc
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRed
import java.text.SimpleDateFormat
import java.util.Locale

@Composable
fun SettingsScreen(
    profile: UserProfileDoc?,
    auditLogs: List<AuditLogDoc>,
    auditFilter: AuditSeverity?,
    isOAuthConfigured: Boolean,
    onStrategyChange: (RoutingStrategy) -> Unit,
    onAuditFilterChange: (AuditSeverity?) -> Unit,
    onClearAuditLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeStrategy = profile?.strategy ?: RoutingStrategy.AUTOMATIC
    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
    val filteredLogs = remember(auditLogs, auditFilter) {
        if (auditFilter == null) auditLogs else auditLogs.filter { it.auditSeverity == auditFilter }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Settings & Audit", style = MaterialTheme.typography.headlineSmall)
        }

        // Storage Routing Strategy
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Storage Routing Strategy", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Only ready accounts with verified quota are eligible for automatic routing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    RoutingStrategy.entries.forEach { strategy ->
                        Row(
                            verticalAlignment = Alignment.Top,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onStrategyChange(strategy) }
                                .padding(vertical = 6.dp)
                        ) {
                            RadioButton(
                                selected = activeStrategy == strategy,
                                onClick = { onStrategyChange(strategy) }
                            )
                            Column {
                                Text(strategy.label, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    strategy.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // Security & OAuth Architecture Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("Security & Credential Vault", style = MaterialTheme.typography.titleMedium)
                    }
                    SecurityDetailRow(
                        label = "Drive OAuth Mode",
                        value = "OAuth 2.0 PKCE (S256)"
                    )
                    SecurityDetailRow(
                        label = "OAuth Client ID",
                        value = if (isOAuthConfigured) "Configured" else "Missing in Secrets",
                        isWarning = !isOAuthConfigured
                    )
                    SecurityDetailRow(
                        label = "Token Encryption",
                        value = "Android Keystore AES-256-GCM"
                    )
                    SecurityDetailRow(
                        label = "Cloud Sync Isolation",
                        value = "No tokens stored in Firestore"
                    )
                    SecurityDetailRow(
                        label = "Redirect URI",
                        value = "com.aistudio.ninelives.kqvxmz:/oauth2redirect"
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = StatusEmerald, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Firebase Auth is strictly separated from your 9 Drive OAuth connections.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Audit Log Header + Filters
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Operational Audit Log", style = MaterialTheme.typography.titleMedium)
                if (auditLogs.isNotEmpty()) {
                    TextButton(onClick = onClearAuditLogs) { Text("Clear") }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = auditFilter == null,
                    onClick = { onAuditFilterChange(null) },
                    label = { Text("All") }
                )
                AuditSeverity.entries.forEach { sev ->
                    FilterChip(
                        selected = auditFilter == sev,
                        onClick = { onAuditFilterChange(if (auditFilter == sev) null else sev) },
                        label = { Text(sev.label) }
                    )
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item {
                Text(
                    "No audit entries match the current filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        } else {
            items(filteredLogs, key = { it.id }) { log ->
                val sevColor = when (log.auditSeverity) {
                    AuditSeverity.INFO -> StatusEmerald
                    AuditSeverity.WARNING -> StatusAmber
                    AuditSeverity.ERROR -> StatusRed
                }
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                log.action,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.SemiBold,
                                color = sevColor
                            )
                            Text(
                                log.createdAt?.toDate()?.let { dateFmt.format(it) } ?: "Pending",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(log.message, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun SecurityDetailRow(
    label: String,
    value: String,
    isWarning: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.Medium,
            color = if (isWarning) StatusAmber else MaterialTheme.colorScheme.onSurface
        )
    }
}
