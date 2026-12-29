package com.example.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.StorageAccountDoc
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.ui.auth.onGoogleSignInClicked
import com.example.ui.auth.signOutFromNineLives
import com.example.ui.components.AccountAvatar
import com.example.ui.components.ConfirmTrashDialog
import com.example.ui.components.DisconnectAccountDialog
import com.example.ui.components.FileInfoSheet
import com.example.ui.components.FolderNameDialog
import com.example.ui.components.InlineBanner
import com.example.ui.components.MoveFileDialog
import com.example.ui.components.PermanentDeleteDialog
import com.example.ui.components.ProfileSheet
import com.example.ui.components.UnifiedLogo
import com.example.ui.components.UploadDestinationDialog
import com.example.ui.components.UploadManagerSheet
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.FileExplorerScreen
import com.example.ui.screens.RecentFilesScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StorageManagementScreen
import com.example.ui.screens.TrashScreen

enum class NineLivesTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
) {
    OVERVIEW("Home", Icons.Filled.Dashboard, Icons.Outlined.Dashboard, "nav_home"),
    FILES("Files", Icons.Filled.Folder, Icons.Outlined.Folder, "nav_files"),
    ACCOUNTS("Drives", Icons.Filled.Cloud, Icons.Outlined.Cloud, "nav_accounts"),
    TRASH("Trash", Icons.Filled.Delete, Icons.Outlined.DeleteOutline, "nav_trash"),
    SETTINGS("Settings", Icons.Filled.Settings, Icons.Outlined.Settings, "nav_settings")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NineLivesApp(
    viewModel: NineLivesViewModel,
    isGuest: Boolean,
    isLocalGuest: Boolean,
    pendingOAuthUri: Uri?,
    onOAuthUriConsumed: () -> Unit,
    onGoogleConnected: (String) -> Unit,
    onSignOutComplete: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val profileState by viewModel.profileState.collectAsStateWithLifecycle()
    val accountsState by viewModel.accountsState.collectAsStateWithLifecycle()
    val foldersState by viewModel.foldersState.collectAsStateWithLifecycle()
    val filesState by viewModel.filesState.collectAsStateWithLifecycle()
    val uploadsState by viewModel.uploadsState.collectAsStateWithLifecycle()
    val auditLogsState by viewModel.auditLogsState.collectAsStateWithLifecycle()
    val poolSummary by viewModel.poolSummary.collectAsStateWithLifecycle()
    val banner by viewModel.banner.collectAsStateWithLifecycle()
    val isSyncingAll by viewModel.isSyncingAll.collectAsStateWithLifecycle()
    val syncingAccountIds by viewModel.syncingAccountIds.collectAsStateWithLifecycle()
    val currentFolderId by viewModel.currentFolderId.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    val selectedAccountFilterId by viewModel.selectedAccountFilterId.collectAsStateWithLifecycle()
    val sortOption by viewModel.sortOption.collectAsStateWithLifecycle()
    val isGridView by viewModel.isGridView.collectAsStateWithLifecycle()
    val auditFilter by viewModel.auditSeverityFilter.collectAsStateWithLifecycle()

    val profile = (profileState as? DataState.Success)?.data
    val accounts = (accountsState as? DataState.Success)?.data.orEmpty()
    val folders = (foldersState as? DataState.Success)?.data.orEmpty()
    val files = (filesState as? DataState.Success)?.data.orEmpty()
    val uploads = (uploadsState as? DataState.Success)?.data.orEmpty()
    val auditLogs = (auditLogsState as? DataState.Success)?.data.orEmpty()
    val activeUploadsCount = remember(uploads) { uploads.count { !it.uploadStatus.isTerminal } }

    var selectedTabName by rememberSaveable { mutableStateOf(NineLivesTab.OVERVIEW.name) }
    val selectedTab = remember(selectedTabName) {
        NineLivesTab.entries.firstOrNull { it.name == selectedTabName } ?: NineLivesTab.OVERVIEW
    }
    var showRecentOverlay by rememberSaveable { mutableStateOf(false) }
    var showUploadSheet by remember { mutableStateOf(false) }
    var showUploadDestDialog by remember { mutableStateOf(false) }
    var pendingManualUploadAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var showProfileSheet by remember { mutableStateOf(false) }
    var showCreateFolderDialog by remember { mutableStateOf(false) }
    var isConnectingGoogle by remember { mutableStateOf(false) }
    var selectedFileIdForInfo by rememberSaveable { mutableStateOf<String?>(null) }
    var fileToRename by remember { mutableStateOf<UnifiedFileDoc?>(null) }
    var fileToMove by remember { mutableStateOf<UnifiedFileDoc?>(null) }
    var fileToTrash by remember { mutableStateOf<UnifiedFileDoc?>(null) }
    var folderToRename by remember { mutableStateOf<VirtualFolderDoc?>(null) }
    var folderToTrash by remember { mutableStateOf<VirtualFolderDoc?>(null) }
    var permanentDeleteFile by remember { mutableStateOf<UnifiedFileDoc?>(null) }
    var permanentDeleteFolder by remember { mutableStateOf<VirtualFolderDoc?>(null) }
    var accountToDisconnect by remember { mutableStateOf<StorageAccountDoc?>(null) }
    var pendingDownloadFileId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDownloadUri by rememberSaveable { mutableStateOf<String?>(null) }

    val selectedFileForInfo = remember(selectedFileIdForInfo, files) {
        selectedFileIdForInfo?.let { id -> files.firstOrNull { it.id == id && !it.trashed } }
    }

    // Reset stale folder selection if deleted/trashed externally
    LaunchedEffect(foldersState, currentFolderId) {
        if (foldersState is DataState.Success && currentFolderId != null) {
            val active = (foldersState as DataState.Success<List<VirtualFolderDoc>>).data
            if (active.none { it.id == currentFolderId && !it.trashed }) {
                viewModel.navigateToFolder(null)
            }
        }
    }

    // Reset stale account filter if account disappears
    LaunchedEffect(accountsState, selectedAccountFilterId) {
        if (accountsState is DataState.Success && selectedAccountFilterId != null) {
            val list = (accountsState as DataState.Success<List<StorageAccountDoc>>).data
            if (list.none { it.id == selectedAccountFilterId }) {
                viewModel.setSelectedAccountFilter(null)
            }
        }
    }

    // Execute pending download once filesState is loaded (survives activity recreation)
    LaunchedEffect(filesState, pendingDownloadFileId, pendingDownloadUri) {
        val fileId = pendingDownloadFileId
        val uriStr = pendingDownloadUri
        if (fileId != null && uriStr != null && filesState is DataState.Success) {
            val file = (filesState as DataState.Success<List<UnifiedFileDoc>>).data.firstOrNull { it.id == fileId }
            if (file != null) {
                viewModel.downloadFileToUri(file, uriStr.toUri())
            } else {
                viewModel.showBanner("File no longer available.", isError = true)
            }
            pendingDownloadFileId = null
            pendingDownloadUri = null
        }
    }

    // Forward incoming OAuth PKCE redirect URIs cleanly
    LaunchedEffect(pendingOAuthUri) {
        if (pendingOAuthUri != null) {
            viewModel.handleOAuthRedirect(pendingOAuthUri)
            onOAuthUriConsumed()
        }
    }

    val connectGoogleAccount: () -> Unit = {
        if (!isConnectingGoogle) {
            isConnectingGoogle = true
            onGoogleSignInClicked(
                context = context,
                credentialManager = credentialManager,
                linkExistingAnonymous = isGuest && !isLocalGuest,
                onAuthSuccess = { linked ->
                    isConnectingGoogle = false
                    showProfileSheet = false
                    onGoogleConnected(if (linked) "Google linked." else "Signed in with Google.")
                },
                onAuthError = { msg ->
                    isConnectingGoogle = false
                    viewModel.showBanner(msg, isError = true)
                },
                scope = scope,
                onAuthCancelled = {
                    isConnectingGoogle = false
                }
            )
        }
    }

    // Zero-permission SAF multi-file picker for uploads
    val uploadPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.enqueueUpload(
                uris = uris,
                manualAccountId = pendingManualUploadAccountId,
                targetFolderId = if (selectedTab == NineLivesTab.FILES && !showRecentOverlay) currentFolderId else null
            )
            showUploadSheet = true
        }
        pendingManualUploadAccountId = null
    }

    // Zero-permission SAF save dialog for downloads
    val downloadLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        if (destUri != null && pendingDownloadFileId != null) {
            pendingDownloadUri = destUri.toString()
        } else {
            pendingDownloadFileId = null
            pendingDownloadUri = null
        }
    }

    // Back handler for nested Explorer folders & secondary views
    BackHandler(enabled = showRecentOverlay || (selectedTab == NineLivesTab.FILES && currentFolderId != null) || selectedTab != NineLivesTab.OVERVIEW) {
        when {
            showRecentOverlay -> showRecentOverlay = false
            selectedTab == NineLivesTab.FILES && currentFolderId != null -> {
                val parent = folders.firstOrNull { it.id == currentFolderId }?.parentFolderId
                viewModel.navigateToFolder(parent)
            }
            selectedTab != NineLivesTab.OVERVIEW -> selectedTabName = NineLivesTab.OVERVIEW.name
        }
    }

    val launchOAuth: (String?) -> Unit = { reconnectId ->
        val intent = viewModel.startConnectGoogleDrive(reconnectId)
        if (intent != null) {
            try {
                context.startActivity(intent)
            } catch (_: Exception) {
                viewModel.showBanner("No browser found.", isError = true)
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = { UnifiedLogo(size = 30.dp, showWordmark = true) },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    ),
                    actions = {
                        IconButton(
                            onClick = { showRecentOverlay = !showRecentOverlay },
                            modifier = Modifier.testTag("top_recent_button")
                        ) {
                            Icon(
                                if (showRecentOverlay) Icons.Filled.History else Icons.Outlined.History,
                                contentDescription = "Recent",
                                tint = if (showRecentOverlay) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { showUploadSheet = true },
                            modifier = Modifier.testTag("top_uploads_button")
                        ) {
                            BadgedBox(
                                badge = {
                                    if (activeUploadsCount > 0) {
                                        Badge { Text(activeUploadsCount.toString()) }
                                    }
                                }
                            ) {
                                Icon(Icons.Outlined.CloudUpload, contentDescription = "Uploads")
                            }
                        }
                        IconButton(
                            onClick = { showProfileSheet = true },
                            modifier = Modifier.testTag("top_profile_button")
                        ) {
                            AccountAvatar(
                                displayName = if (isGuest) "Guest" else (profile?.displayName ?: "User"),
                                avatarUrl = if (isGuest) null else profile?.avatarUrl,
                                accentColorHex = if (isGuest) "#475569" else "#2563EB",
                                size = 30.dp
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
                    ) {
                        NineLivesTab.entries.forEach { tab ->
                            val selected = !showRecentOverlay && selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { showRecentOverlay = false; selectedTabName = tab.name },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        Spacer(Modifier.size(8.dp))
                        NineLivesTab.entries.forEach { tab ->
                            val selected = !showRecentOverlay && selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { showRecentOverlay = false; selectedTabName = tab.name },
                                icon = {
                                    Icon(
                                        if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxSize()) {
                    // Surface Firestore read errors if any
                    val streamError = listOfNotNull(
                        (profileState as? DataState.Error)?.message,
                        (accountsState as? DataState.Error)?.message,
                        (filesState as? DataState.Error)?.message
                    ).firstOrNull()
                    if (streamError != null) {
                        InlineBanner(
                            text = streamError,
                            isError = true,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }

                    AnimatedVisibility(visible = banner != null) {
                        banner?.let { msg ->
                            InlineBanner(
                                text = msg.text,
                                isError = msg.isError,
                                onDismiss = { viewModel.clearBanner() },
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                        if (showRecentOverlay) {
                            RecentFilesScreen(
                                accounts = accounts,
                                files = files,
                                onFileClick = { selectedFileIdForInfo = it.id }
                            )
                        } else {
                            when (selectedTab) {
                                NineLivesTab.OVERVIEW -> DashboardScreen(
                                    summary = poolSummary,
                                    accounts = accounts,
                                    files = files,
                                    uploads = uploads,
                                    isGuest = isGuest,
                                    isConnectingGoogle = isConnectingGoogle,
                                    isSyncingAll = isSyncingAll,
                                    isOAuthConfigured = viewModel.isOAuthConfigured,
                                    onConnectGoogle = connectGoogleAccount,
                                    onConnectAccount = { launchOAuth(null) },
                                    onSyncAll = { viewModel.syncAllAccounts() },
                                    onUploadClick = { showUploadDestDialog = true },
                                    onOpenAccountsTab = { selectedTabName = NineLivesTab.ACCOUNTS.name },
                                    onOpenFilesTab = { selectedTabName = NineLivesTab.FILES.name },
                                    onOpenUploadsSheet = { showUploadSheet = true },
                                    onFileClick = { selectedFileIdForInfo = it.id }
                                )
                                NineLivesTab.FILES -> FileExplorerScreen(
                                    accounts = accounts,
                                    folders = folders,
                                    files = files,
                                    currentFolderId = currentFolderId,
                                    searchQuery = searchQuery,
                                    selectedCategory = selectedCategory,
                                    selectedAccountFilterId = selectedAccountFilterId,
                                    sortOption = sortOption,
                                    isGridView = isGridView,
                                    onNavigateFolder = viewModel::navigateToFolder,
                                    onSearchChange = viewModel::setSearchQuery,
                                    onCategorySelect = viewModel::setSelectedCategory,
                                    onAccountFilterSelect = viewModel::setSelectedAccountFilter,
                                    onSortChange = viewModel::setSortOption,
                                    onToggleGridView = viewModel::toggleGridView,
                                    onCreateFolderClick = { showCreateFolderDialog = true },
                                    onFileClick = { selectedFileIdForInfo = it.id },
                                    onRenameFolderClick = { folderToRename = it },
                                    onTrashFolderClick = { folderToTrash = it }
                                )
                                NineLivesTab.ACCOUNTS -> StorageManagementScreen(
                                    profile = profile,
                                    accounts = accounts,
                                    syncingAccountIds = syncingAccountIds,
                                    isOAuthConfigured = viewModel.isOAuthConfigured,
                                    hasStoredTokens = viewModel::hasStoredTokens,
                                    onConnectNewAccount = { launchOAuth(null) },
                                    onReconnectAccount = { launchOAuth(it.id) },
                                    onSyncAccount = { viewModel.syncAccount(it) },
                                    onRefreshQuota = { viewModel.refreshQuota(it) },
                                    onSetPrimaryAccount = viewModel::setPrimaryAccount,
                                    onDisconnectClick = { accountToDisconnect = it }
                                )
                                NineLivesTab.TRASH -> TrashScreen(
                                    accounts = accounts,
                                    folders = folders,
                                    files = files,
                                    onRestoreFile = { viewModel.setFileTrashed(it, false) },
                                    onDeleteFilePermanently = { permanentDeleteFile = it },
                                    onRestoreFolder = { viewModel.setFolderTrashed(it, false) },
                                    onDeleteFolderPermanently = { permanentDeleteFolder = it }
                                )
                                NineLivesTab.SETTINGS -> SettingsScreen(
                                    profile = profile,
                                    auditLogs = auditLogs,
                                    auditFilter = auditFilter,
                                    isGuest = isGuest,
                                    isConnectingGoogle = isConnectingGoogle,
                                    isOAuthConfigured = viewModel.isOAuthConfigured,
                                    onConnectGoogle = connectGoogleAccount,
                                    onSignOut = { signOutFromNineLives(credentialManager, scope, onSignOutComplete) },
                                    onStrategyChange = viewModel::updateRoutingStrategy,
                                    onAuditFilterChange = viewModel::setAuditSeverityFilter,
                                    onClearAuditLogs = viewModel::clearAuditLogs
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Dialogs & Bottom Sheets ---
    if (showUploadSheet) {
        UploadManagerSheet(
            uploads = uploads,
            onDismiss = { showUploadSheet = false },
            onRetry = viewModel::retryUpload,
            onPause = viewModel::pauseUpload,
            onCancel = viewModel::cancelUpload
        )
    }

    if (showUploadDestDialog) {
        UploadDestinationDialog(
            accounts = accounts,
            routingLabel = profile?.strategy?.label ?: "Balanced",
            onDismiss = { showUploadDestDialog = false },
            onPickFiles = { manualId ->
                showUploadDestDialog = false
                pendingManualUploadAccountId = manualId
                uploadPickerLauncher.launch(arrayOf("*/*"))
            }
        )
    }

    if (showProfileSheet) {
        ProfileSheet(
            profile = profile,
            accounts = accounts,
            isGuest = isGuest,
            isConnectingGoogle = isConnectingGoogle,
            onDismiss = { showProfileSheet = false },
            onConnectGoogle = connectGoogleAccount,
            onSetPrimaryAccount = viewModel::setPrimaryAccount,
            onSignOut = {
                showProfileSheet = false
                signOutFromNineLives(credentialManager, scope, onSignOutComplete)
            }
        )
    }

    if (showCreateFolderDialog) {
        FolderNameDialog(
            title = "New Folder",
            confirmLabel = "Create",
            onDismiss = { showCreateFolderDialog = false },
            onConfirm = { name ->
                showCreateFolderDialog = false
                viewModel.createFolder(name, selectedAccountFilterId, currentFolderId)
            }
        )
    }

    selectedFileForInfo?.let { file ->
        FileInfoSheet(
            file = file,
            account = accounts.firstOrNull { it.id == file.storageAccountId },
            onDismiss = { selectedFileIdForInfo = null },
            onRename = { selectedFileIdForInfo = null; fileToRename = file },
            onMove = { selectedFileIdForInfo = null; fileToMove = file },
            onDownload = {
                selectedFileIdForInfo = null
                pendingDownloadUri = null
                pendingDownloadFileId = file.id
                val exportName = if (file.mimeType.startsWith("application/vnd.google-apps.") && !file.name.endsWith(".pdf")) {
                    "${file.name}.pdf"
                } else file.name
                downloadLauncher.launch(exportName)
            },
            onOpenInDrive = {
                selectedFileIdForInfo = null
                val link = file.webViewLink
                val parsed = link?.let { runCatching { it.toUri() }.getOrNull() }
                if (parsed != null && (parsed.scheme == "https" || parsed.scheme == "http")) {
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, parsed))
                    } catch (_: Exception) {
                        viewModel.showBanner("Cannot open link.", isError = true)
                    }
                }
            },
            onTrash = { selectedFileIdForInfo = null; fileToTrash = file }
        )
    }

    fileToRename?.let { file ->
        FolderNameDialog(
            title = "Rename File",
            initialName = file.name,
            confirmLabel = "Rename",
            onDismiss = { fileToRename = null },
            onConfirm = { name ->
                fileToRename = null
                viewModel.renameFile(file, name)
            }
        )
    }

    folderToRename?.let { folder ->
        FolderNameDialog(
            title = "Rename Folder",
            initialName = folder.name,
            confirmLabel = "Rename",
            onDismiss = { folderToRename = null },
            onConfirm = { name ->
                folderToRename = null
                viewModel.renameFolder(folder, name)
            }
        )
    }

    fileToMove?.let { file ->
        MoveFileDialog(
            file = file,
            folders = folders,
            onDismiss = { fileToMove = null },
            onMove = { target ->
                fileToMove = null
                viewModel.moveFileToFolder(file, target)
            }
        )
    }

    fileToTrash?.let { file ->
        ConfirmTrashDialog(
            itemName = file.name,
            isFolder = false,
            onDismiss = { fileToTrash = null },
            onConfirm = { fileToTrash = null; viewModel.setFileTrashed(file, true) }
        )
    }

    folderToTrash?.let { folder ->
        ConfirmTrashDialog(
            itemName = folder.name,
            isFolder = true,
            onDismiss = { folderToTrash = null },
            onConfirm = { folderToTrash = null; viewModel.setFolderTrashed(folder, true) }
        )
    }

    permanentDeleteFile?.let { file ->
        PermanentDeleteDialog(
            itemName = file.name,
            onDismiss = { permanentDeleteFile = null },
            onConfirm = { permanentDeleteFile = null; viewModel.permanentlyDeleteFile(file) }
        )
    }

    permanentDeleteFolder?.let { folder ->
        PermanentDeleteDialog(
            itemName = folder.name,
            onDismiss = { permanentDeleteFolder = null },
            onConfirm = { permanentDeleteFolder = null; viewModel.permanentlyDeleteFolder(folder) }
        )
    }

    accountToDisconnect?.let { acct ->
        DisconnectAccountDialog(
            account = acct,
            onDismiss = { accountToDisconnect = null },
            onConfirm = { accountToDisconnect = null; viewModel.disconnectAccount(acct) }
        )
    }
}
