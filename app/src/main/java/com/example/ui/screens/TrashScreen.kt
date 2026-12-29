package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.RestoreFromTrash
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.formatBytes
import com.example.ui.components.EmptyStateCard

@Composable
fun TrashScreen(
    accounts: List<StorageAccountDoc>,
    folders: List<VirtualFolderDoc>,
    files: List<UnifiedFileDoc>,
    onRestoreFile: (UnifiedFileDoc) -> Unit,
    onDeleteFilePermanently: (UnifiedFileDoc) -> Unit,
    onRestoreFolder: (VirtualFolderDoc) -> Unit,
    onDeleteFolderPermanently: (VirtualFolderDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val trashedFolders = remember(folders) { folders.filter { it.trashed } }
    val trashedFiles = remember(files) { files.filter { it.trashed } }

    if (trashedFolders.isEmpty() && trashedFiles.isEmpty()) {
        Box(modifier = modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            EmptyStateCard(
                icon = Icons.Outlined.DeleteOutline,
                title = "Trash is empty",
                description = "Trashed Google Drive files and folders appear here so you can restore them or permanently delete them."
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Trash", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Restoring or permanently deleting updates Google Drive directly.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        items(trashedFolders, key = { "tf_${it.id}" }) { folder ->
            val acct = accountsById[folder.storageAccountId]
            TrashItemCard(
                name = folder.name,
                subtitle = "Folder · ${acct?.googleEmail ?: "Account"}",
                isFolder = true,
                onRestore = { onRestoreFolder(folder) },
                onPermanentDelete = { onDeleteFolderPermanently(folder) }
            )
        }

        items(trashedFiles, key = { "ti_${it.id}" }) { file ->
            val acct = accountsById[file.storageAccountId]
            TrashItemCard(
                name = file.name,
                subtitle = "${formatBytes(file.sizeBytes)} · ${acct?.googleEmail ?: "Account"}",
                isFolder = false,
                onRestore = { onRestoreFile(file) },
                onPermanentDelete = { onDeleteFilePermanently(file) }
            )
        }
    }
}

@Composable
private fun TrashItemCard(
    name: String,
    subtitle: String,
    isFolder: Boolean,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isFolder) Icons.Outlined.Folder else Icons.AutoMirrored.Outlined.InsertDriveFile,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onRestore,
                    modifier = Modifier.weight(1f).height(48.dp)
                ) {
                    Icon(Icons.Outlined.RestoreFromTrash, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Restore")
                }
                TextButton(
                    onClick = onPermanentDelete,
                    modifier = Modifier.height(48.dp)
                ) {
                    Icon(
                        Icons.Outlined.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
