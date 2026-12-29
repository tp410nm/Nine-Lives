package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.UploadSessionDoc
import com.example.data.model.UploadStatus
import com.example.data.model.formatBytes
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.StatusEmerald
import com.example.ui.theme.StatusRed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UploadManagerSheet(
    uploads: List<UploadSessionDoc>,
    onDismiss: () -> Unit,
    onRetry: (UploadSessionDoc) -> Unit,
    onPause: (String) -> Unit,
    onCancel: (String) -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Upload Manager", style = MaterialTheme.typography.titleLarge)
                Text(
                    "${uploads.count { !it.uploadStatus.isTerminal }} active",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (uploads.isEmpty()) {
                EmptyStateCard(
                    icon = Icons.Outlined.CloudUpload,
                    title = "No uploads yet",
                    description = "Uploads use real resumable Google Drive API v3 sessions with live progress and retry support."
                )
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(uploads, key = { it.id }) { session ->
                        val status = session.uploadStatus
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            session.fileName,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            "${session.targetAccountEmail ?: "Routing..."} · ${formatBytes(session.uploadedBytes)} / ${formatBytes(session.totalBytes)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = JetBrainsMono,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(4.dp))
                                    when (status) {
                                        UploadStatus.UPLOADING, UploadStatus.QUEUED -> {
                                            IconButton(onClick = { onPause(session.id) }) {
                                                Icon(Icons.Outlined.Pause, contentDescription = "Pause upload")
                                            }
                                            IconButton(onClick = { onCancel(session.id) }) {
                                                Icon(Icons.Outlined.Close, contentDescription = "Cancel upload")
                                            }
                                        }
                                        UploadStatus.PAUSED, UploadStatus.FAILED -> {
                                            IconButton(onClick = { onRetry(session) }) {
                                                Icon(Icons.Outlined.Replay, contentDescription = "Retry upload")
                                            }
                                            IconButton(onClick = { onCancel(session.id) }) {
                                                Icon(Icons.Outlined.Close, contentDescription = "Cancel upload")
                                            }
                                        }
                                        else -> Unit
                                    }
                                }
                                LinearProgressIndicator(
                                    progress = { session.progressFraction },
                                    color = when (status) {
                                        UploadStatus.COMPLETED -> StatusEmerald
                                        UploadStatus.FAILED -> StatusRed
                                        else -> MaterialTheme.colorScheme.primary
                                    },
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp))
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        status.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = when (status) {
                                            UploadStatus.COMPLETED -> StatusEmerald
                                            UploadStatus.FAILED -> StatusRed
                                            else -> MaterialTheme.colorScheme.primary
                                        }
                                    )
                                    Text(
                                        "${(session.progressFraction * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = JetBrainsMono,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!session.errorMessage.isNullOrBlank()) {
                                    Text(
                                        session.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = StatusRed
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
