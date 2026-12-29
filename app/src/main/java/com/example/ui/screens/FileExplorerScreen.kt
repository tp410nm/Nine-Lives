package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Slideshow
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.FileCategory
import com.example.data.model.FileSortOption
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.formatBytes
import com.example.ui.components.EmptyStateCard
import com.example.ui.theme.parseHexColor
import java.util.Locale

@Composable
fun FileExplorerScreen(
    accounts: List<StorageAccountDoc>,
    folders: List<VirtualFolderDoc>,
    files: List<UnifiedFileDoc>,
    currentFolderId: String?,
    searchQuery: String,
    selectedCategory: FileCategory?,
    selectedAccountFilterId: String?,
    sortOption: FileSortOption,
    isGridView: Boolean,
    onNavigateFolder: (String?) -> Unit,
    onSearchChange: (String) -> Unit,
    onCategorySelect: (FileCategory?) -> Unit,
    onAccountFilterSelect: (String?) -> Unit,
    onSortChange: (FileSortOption) -> Unit,
    onToggleGridView: () -> Unit,
    onCreateFolderClick: () -> Unit,
    onFileClick: (UnifiedFileDoc) -> Unit,
    onRenameFolderClick: (VirtualFolderDoc) -> Unit,
    onTrashFolderClick: (VirtualFolderDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSortMenu by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }

    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val activeFolders = remember(folders) { folders.filter { !it.trashed } }
    val foldersById = remember(activeFolders) { activeFolders.associateBy { it.id } }
    val activeFiles = remember(files) { files.filter { !it.trashed } }

    // Breadcrumb trail
    val breadcrumbs = remember(currentFolderId, foldersById) {
        val trail = mutableListOf<VirtualFolderDoc>()
        var cursor = currentFolderId?.let { foldersById[it] }
        val seen = mutableSetOf<String>()
        while (cursor != null && seen.add(cursor.id)) {
            trail.add(cursor)
            cursor = cursor.parentFolderId?.let { foldersById[it] }
        }
        trail.reversed()
    }

    val isSearching = searchQuery.isNotBlank() || selectedCategory != null

    val visibleFolders = remember(activeFolders, currentFolderId, selectedAccountFilterId, searchQuery, isSearching) {
        activeFolders.filter { folder ->
            val acctMatch = selectedAccountFilterId == null || folder.storageAccountId == selectedAccountFilterId
            val parentMatch = if (isSearching) true else folder.parentFolderId == currentFolderId
            val queryMatch = searchQuery.isBlank() || folder.name.contains(searchQuery, ignoreCase = true)
            acctMatch && parentMatch && queryMatch
        }.sortedBy { it.name.lowercase(Locale.US) }
    }

    val visibleFiles = remember(activeFiles, currentFolderId, selectedAccountFilterId, searchQuery, selectedCategory, sortOption, isSearching) {
        val filtered = activeFiles.filter { file ->
            val acctMatch = selectedAccountFilterId == null || file.storageAccountId == selectedAccountFilterId
            val parentMatch = if (isSearching) true else file.folderId == currentFolderId
            val queryMatch = searchQuery.isBlank() ||
                file.name.contains(searchQuery, ignoreCase = true) ||
                file.virtualPath.contains(searchQuery, ignoreCase = true)
            val catMatch = selectedCategory == null || file.fileCategory == selectedCategory
            acctMatch && parentMatch && queryMatch && catMatch
        }
        when (sortOption) {
            FileSortOption.MODIFIED_DESC -> filtered.sortedByDescending { it.driveModifiedEpochMs }
            FileSortOption.NAME_ASC -> filtered.sortedBy { it.name.lowercase(Locale.US) }
            FileSortOption.NAME_DESC -> filtered.sortedByDescending { it.name.lowercase(Locale.US) }
            FileSortOption.SIZE_DESC -> filtered.sortedByDescending { it.sizeBytes }
            FileSortOption.SIZE_ASC -> filtered.sortedBy { it.sizeBytes }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Search + View Controls
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("Search across all drives") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .weight(1f)
                    .testTag("explorer_search_input")
            )
            IconButton(
                onClick = onCreateFolderClick,
                modifier = Modifier.testTag("explorer_create_folder_button")
            ) {
                Icon(Icons.Outlined.CreateNewFolder, contentDescription = "Create folder")
            }
            Box {
                IconButton(onClick = { showSortMenu = true }) {
                    Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = "Sort files")
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    FileSortOption.entries.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(option.label) },
                            onClick = {
                                onSortChange(option)
                                showSortMenu = false
                            }
                        )
                    }
                }
            }
            IconButton(onClick = onToggleGridView) {
                Icon(
                    if (isGridView) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                    contentDescription = if (isGridView) "Switch to list view" else "Switch to grid view"
                )
            }
        }

        // Breadcrumbs
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { onNavigateFolder(null) }) {
                Text(
                    "All Drives",
                    fontWeight = if (currentFolderId == null) FontWeight.Bold else FontWeight.Normal
                )
            }
            breadcrumbs.forEach { crumb ->
                Text("/", color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { onNavigateFolder(crumb.id) }) {
                    Text(
                        crumb.name,
                        fontWeight = if (crumb.id == currentFolderId) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1
                    )
                }
            }
        }

        // Account + Category filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                FilterChip(
                    selected = selectedAccountFilterId != null,
                    onClick = { showAccountMenu = true },
                    label = {
                        Text(
                            accountsById[selectedAccountFilterId]?.displayName ?: "All Accounts",
                            maxLines = 1
                        )
                    }
                )
                DropdownMenu(expanded = showAccountMenu, onDismissRequest = { showAccountMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("All Accounts") },
                        onClick = { onAccountFilterSelect(null); showAccountMenu = false }
                    )
                    accounts.forEach { acct ->
                        DropdownMenuItem(
                            text = { Text(acct.googleEmail, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            onClick = { onAccountFilterSelect(acct.id); showAccountMenu = false }
                        )
                    }
                }
            }
            FileCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { onCategorySelect(if (selectedCategory == cat) null else cat) },
                    label = { Text(cat.label) }
                )
            }
        }

        if (visibleFolders.isEmpty() && visibleFiles.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                EmptyStateCard(
                    icon = Icons.Outlined.Folder,
                    title = if (isSearching) "No matching items" else "This folder is empty",
                    description = if (isSearching) {
                        "Try adjusting your search query, category filter, or selected Drive account."
                    } else {
                        "Upload files, create a folder, or run Sync from the Accounts tab to populate your unified filesystem."
                    }
                )
            }
        } else if (isGridView) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 156.dp),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visibleFolders, key = { "gf_${it.id}" }) { folder ->
                    FolderCard(
                        folder = folder,
                        account = accountsById[folder.storageAccountId],
                        onClick = { onNavigateFolder(folder.id) },
                        onRename = { onRenameFolderClick(folder) },
                        onTrash = { onTrashFolderClick(folder) }
                    )
                }
                items(visibleFiles, key = { "g_${it.id}" }) { file ->
                    FileGridCard(
                        file = file,
                        account = accountsById[file.storageAccountId],
                        onClick = { onFileClick(file) }
                    )
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(visibleFolders, key = { "f_${it.id}" }) { folder ->
                    FolderRow(
                        folder = folder,
                        account = accountsById[folder.storageAccountId],
                        onClick = { onNavigateFolder(folder.id) },
                        onRename = { onRenameFolderClick(folder) },
                        onTrash = { onTrashFolderClick(folder) }
                    )
                }
                items(visibleFiles, key = { "i_${it.id}" }) { file ->
                    FileListRow(
                        file = file,
                        account = accountsById[file.storageAccountId],
                        onClick = { onFileClick(file) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderRow(
    folder: VirtualFolderDoc,
    account: StorageAccountDoc?,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onTrash: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Folder,
                contentDescription = "Folder",
                tint = parseHexColor(account?.accountColor ?: "#2563EB"),
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    account?.googleEmail ?: "Account",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "Folder actions")
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { menuExpanded = false; onRename() })
                    DropdownMenuItem(text = { Text("Move to Trash") }, onClick = { menuExpanded = false; onTrash() })
                }
            }
        }
    }
}

@Composable
private fun FolderCard(
    folder: VirtualFolderDoc,
    account: StorageAccountDoc?,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onTrash: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Outlined.Folder,
                    contentDescription = "Folder",
                    tint = parseHexColor(account?.accountColor ?: "#2563EB"),
                    modifier = Modifier.size(28.dp)
                )
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "Folder actions", modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { menuExpanded = false; onRename() })
                        DropdownMenuItem(text = { Text("Move to Trash") }, onClick = { menuExpanded = false; onTrash() })
                    }
                }
            }
            Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                account?.displayName ?: "Folder",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
fun FileListRow(
    file: UnifiedFileDoc,
    account: StorageAccountDoc?,
    onClick: () -> Unit
) {
    val accent = parseHexColor(account?.accountColor ?: "#2563EB")
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = accent.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = categoryIcon(file.fileCategory),
                    contentDescription = file.fileCategory.label,
                    tint = accent,
                    modifier = Modifier.padding(9.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${formatBytes(file.sizeBytes)} · ${account?.googleEmail ?: "Unknown"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun FileGridCard(
    file: UnifiedFileDoc,
    account: StorageAccountDoc?,
    onClick: () -> Unit
) {
    val accent = parseHexColor(account?.accountColor ?: "#2563EB")
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                color = accent.copy(alpha = 0.12f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = categoryIcon(file.fileCategory),
                    contentDescription = file.fileCategory.label,
                    tint = accent,
                    modifier = Modifier.padding(10.dp)
                )
            }
            Text(file.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                formatBytes(file.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                account?.displayName ?: "Drive",
                style = MaterialTheme.typography.labelSmall,
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun categoryIcon(category: FileCategory): ImageVector = when (category) {
    FileCategory.IMAGE -> Icons.Outlined.Image
    FileCategory.VIDEO -> Icons.Outlined.VideoFile
    FileCategory.AUDIO -> Icons.Outlined.AudioFile
    FileCategory.PDF -> Icons.Outlined.PictureAsPdf
    FileCategory.SPREADSHEET -> Icons.Outlined.TableChart
    FileCategory.PRESENTATION -> Icons.Outlined.Slideshow
    FileCategory.DOCUMENT -> Icons.Outlined.Description
    FileCategory.ARCHIVE -> Icons.Outlined.FolderZip
    FileCategory.OTHER -> Icons.AutoMirrored.Outlined.InsertDriveFile
}
