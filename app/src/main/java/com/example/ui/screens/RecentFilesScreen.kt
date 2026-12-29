package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.ui.components.EmptyStateCard

@Composable
fun RecentFilesScreen(
    accounts: List<StorageAccountDoc>,
    files: List<UnifiedFileDoc>,
    onFileClick: (UnifiedFileDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val recentFiles = remember(files) {
        files.filter { !it.trashed }
            .sortedByDescending { it.driveModifiedEpochMs }
            .take(100)
    }

    if (recentFiles.isEmpty()) {
        Box(modifier = modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
            EmptyStateCard(
                icon = Icons.Outlined.History,
                title = "No recent files yet",
                description = "Synchronize a Google Drive account or upload files to see recent activity across all nine drives."
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Text(
                text = "Recent Files",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        items(recentFiles, key = { it.id }) { file ->
            FileListRow(
                file = file,
                account = accountsById[file.storageAccountId],
                onClick = { onFileClick(file) }
            )
        }
    }
}
