package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.firebase.NineLivesFirestoreRepository
import com.example.data.local.NineLivesDatabase
import com.example.data.model.AccountStatus
import com.example.data.model.AuditLogDoc
import com.example.data.model.AuditSeverity
import com.example.data.model.FileCategory
import com.example.data.model.FileSortOption
import com.example.data.model.MAX_CONNECTED_ACCOUNTS
import com.example.data.model.RoutingStrategy
import com.example.data.model.StorageAccountDoc
import com.example.data.model.StoragePoolSummary
import com.example.data.model.UnifiedFileDoc
import com.example.data.model.UploadSessionDoc
import com.example.data.model.UserProfileDoc
import com.example.data.model.VirtualFolderDoc
import com.example.data.model.deterministicDocId
import com.example.data.network.DriveCreateFolderRequest
import com.example.data.network.DriveUpdateFileRequest
import com.example.data.network.GoogleOAuthManager
import com.example.data.network.NetworkClient
import com.example.data.security.CredentialVault
import com.example.data.sync.DriveSyncEngine
import com.example.data.upload.UploadManager
import com.example.domain.StorageRouter
import com.example.domain.VirtualPathReconstructor
import com.example.ui.theme.AccountPaletteHex
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

data class BannerMessage(
    val text: String,
    val isError: Boolean = false
)

class NineLivesViewModel(
    private val appContext: Context,
    val currentUserId: String,
    private val firestoreRepo: NineLivesFirestoreRepository,
    val oAuthManager: GoogleOAuthManager,
    private val vault: CredentialVault,
    private val database: NineLivesDatabase
) : ViewModel() {

    private val syncEngine = DriveSyncEngine(
        firestoreRepo = firestoreRepo,
        dao = database.dao(),
        oAuthManager = oAuthManager
    )

    private val uploadManager = UploadManager(
        context = appContext,
        dao = database.dao(),
        firestoreRepo = firestoreRepo,
        oAuthManager = oAuthManager
    )

    private val _banner = MutableStateFlow<BannerMessage?>(null)
    val banner: StateFlow<BannerMessage?> = _banner.asStateFlow()

    private val _isSyncingAll = MutableStateFlow(false)
    val isSyncingAll: StateFlow<Boolean> = _isSyncingAll.asStateFlow()

    private val _syncingAccountIds = MutableStateFlow<Set<String>>(emptySet())
    val syncingAccountIds: StateFlow<Set<String>> = _syncingAccountIds.asStateFlow()

    private val _currentFolderId = MutableStateFlow<String?>(null)
    val currentFolderId: StateFlow<String?> = _currentFolderId.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedCategory = MutableStateFlow<FileCategory?>(null)
    val selectedCategory: StateFlow<FileCategory?> = _selectedCategory.asStateFlow()

    private val _selectedAccountFilterId = MutableStateFlow<String?>(null)
    val selectedAccountFilterId: StateFlow<String?> = _selectedAccountFilterId.asStateFlow()

    private val _sortOption = MutableStateFlow(FileSortOption.MODIFIED_DESC)
    val sortOption: StateFlow<FileSortOption> = _sortOption.asStateFlow()

    private val _isGridView = MutableStateFlow(false)
    val isGridView: StateFlow<Boolean> = _isGridView.asStateFlow()

    private val _auditSeverityFilter = MutableStateFlow<AuditSeverity?>(null)
    val auditSeverityFilter: StateFlow<AuditSeverity?> = _auditSeverityFilter.asStateFlow()

    val isOAuthConfigured: Boolean get() = oAuthManager.isConfigured

    private fun <T> kotlinx.coroutines.flow.Flow<T>.toDataState(defaultError: String): StateFlow<DataState<T>> =
        map<T, DataState<T>> { DataState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                emit(DataState.Error(rootError.message ?: defaultError))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = DataState.Loading
            )

    val profileState: StateFlow<DataState<UserProfileDoc?>> =
        firestoreRepo.observeProfile().toDataState("Failed to load profile.")

    val accountsState: StateFlow<DataState<List<StorageAccountDoc>>> =
        firestoreRepo.observeAccounts().toDataState("Failed to load connected accounts.")

    val foldersState: StateFlow<DataState<List<VirtualFolderDoc>>> =
        firestoreRepo.observeFolders().toDataState("Failed to load folders.")

    val filesState: StateFlow<DataState<List<UnifiedFileDoc>>> =
        firestoreRepo.observeFiles().toDataState("Failed to load virtual files.")

    val uploadsState: StateFlow<DataState<List<UploadSessionDoc>>> =
        firestoreRepo.observeUploadSessions().toDataState("Failed to load upload sessions.")

    val auditLogsState: StateFlow<DataState<List<AuditLogDoc>>> =
        firestoreRepo.observeAuditLogs().toDataState("Failed to load audit logs.")

    val poolSummary: StateFlow<StoragePoolSummary> = combine(
        accountsState,
        filesState,
        foldersState
    ) { acctState, fileState, folderState ->
        val accounts = (acctState as? DataState.Success)?.data.orEmpty()
        val files = (fileState as? DataState.Success)?.data.orEmpty()
        val folders = (folderState as? DataState.Success)?.data.orEmpty()
        StorageRouter.computePoolSummary(accounts, files, folders)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000L), StoragePoolSummary())

    init {
        viewModelScope.launch {
            firestoreRepo.ensureUserProfile().onFailure { err ->
                showBanner(err.localizedMessage ?: "Failed to initialize profile.", isError = true)
            }
        }
    }

    fun showBanner(text: String, isError: Boolean = false) {
        _banner.value = BannerMessage(text = text, isError = isError)
    }

    fun clearBanner() {
        _banner.value = null
    }

    fun hasStoredTokens(accountId: String): Boolean = vault.hasTokens(accountId)

    // --- Explorer Controls ---
    fun navigateToFolder(folderId: String?) { _currentFolderId.value = folderId }
    fun setSearchQuery(query: String) { _searchQuery.value = query }
    fun setSelectedCategory(category: FileCategory?) { _selectedCategory.value = category }
    fun setSelectedAccountFilter(accountId: String?) { _selectedAccountFilterId.value = accountId }
    fun setSortOption(option: FileSortOption) { _sortOption.value = option }
    fun toggleGridView() { _isGridView.value = !_isGridView.value }
    fun setAuditSeverityFilter(severity: AuditSeverity?) { _auditSeverityFilter.value = severity }

    // --- Account OAuth & Management ---
    fun startConnectGoogleDrive(reconnectAccountId: String? = null): Intent? {
        val currentAccounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
        if (reconnectAccountId == null && currentAccounts.size >= MAX_CONNECTED_ACCOUNTS) {
            showBanner("Maximum of $MAX_CONNECTED_ACCOUNTS Google Drive accounts reached.", isError = true)
            return null
        }
        return oAuthManager.buildAuthorizationIntent(reconnectAccountId)
            .onFailure { showBanner(it.localizedMessage ?: "OAuth not configured.", isError = true) }
            .getOrNull()
    }

    fun handleOAuthRedirect(uri: Uri) {
        viewModelScope.launch {
            showBanner("Completing Google Drive connection...")
            val result = oAuthManager.handleRedirectUri(uri)
            result.onSuccess { connected ->
                val existingAccounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
                val matchByEmail = existingAccounts.firstOrNull {
                    it.googleEmail.equals(connected.email, ignoreCase = true)
                }
                val accountId = connected.reconnectAccountId
                    ?: matchByEmail?.id
                    ?: deterministicDocId("acc", currentUserId, connected.googleAccountKey)
                val color = matchByEmail?.accountColor
                    ?: AccountPaletteHex[existingAccounts.size % AccountPaletteHex.size]

                // Save tokens strictly inside encrypted local Android Keystore AES-256-GCM vault
                vault.saveTokens(accountId, connected.tokens)

                firestoreRepo.upsertConnectedAccount(
                    accountId = accountId,
                    googleEmail = connected.email,
                    displayName = connected.displayName,
                    avatarUrl = connected.avatarUrl,
                    accountColor = color,
                    makePrimaryIfFirst = true
                ).onSuccess {
                    showBanner("Connected ${connected.email}. Verifying quota and starting sync...")
                    val tempAccount = StorageAccountDoc(
                        id = accountId,
                        userId = currentUserId,
                        googleEmail = connected.email,
                        displayName = connected.displayName,
                        avatarUrl = connected.avatarUrl,
                        accountColor = color,
                        status = AccountStatus.READY.name
                    )
                    syncAccount(tempAccount, forceFull = false)
                }.onFailure { err ->
                    showBanner(err.localizedMessage ?: "Failed to save connected account.", isError = true)
                }
            }.onFailure { err ->
                showBanner(err.localizedMessage ?: "Google Drive connection failed.", isError = true)
            }
        }
    }

    fun syncAccount(account: StorageAccountDoc, forceFull: Boolean = false) {
        if (account.id in _syncingAccountIds.value) return
        viewModelScope.launch {
            _syncingAccountIds.value = _syncingAccountIds.value + account.id
            val existingFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
            syncEngine.syncAccount(
                userId = currentUserId,
                account = account,
                existingFolders = existingFolders,
                forceFullSync = forceFull
            ).onSuccess { summary ->
                showBanner("Synced ${summary.email} (${summary.mode.lowercase()}): ${summary.filesUpserted} files, ${summary.foldersUpserted} folders.")
            }.onFailure { err ->
                showBanner("Sync error (${account.googleEmail}): ${err.localizedMessage}", isError = true)
            }
            _syncingAccountIds.value = _syncingAccountIds.value - account.id
        }
    }

    fun syncAllAccounts() {
        val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
            .filter { it.accountStatus != AccountStatus.DISCONNECTED }
        if (accounts.isEmpty()) {
            showBanner("No connected active accounts to sync.", isError = true)
            return
        }
        viewModelScope.launch {
            _isSyncingAll.value = true
            val existingFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
            var ok = 0
            var fail = 0
            for (account in accounts) {
                _syncingAccountIds.value = _syncingAccountIds.value + account.id
                val res = syncEngine.syncAccount(currentUserId, account, existingFolders)
                if (res.isSuccess) ok++ else fail++
                _syncingAccountIds.value = _syncingAccountIds.value - account.id
            }
            _isSyncingAll.value = false
            showBanner(
                text = "Sync complete: $ok succeeded" + if (fail > 0) ", $fail failed." else ".",
                isError = fail > 0 && ok == 0
            )
        }
    }

    fun refreshQuota(account: StorageAccountDoc) {
        viewModelScope.launch {
            syncEngine.refreshQuota(account)
                .onSuccess { showBanner("Quota verified for ${account.googleEmail}.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Quota refresh failed.", isError = true) }
        }
    }

    fun setPrimaryAccount(accountId: String?) {
        viewModelScope.launch {
            firestoreRepo.setPrimaryAccount(accountId)
                .onSuccess { showBanner(if (accountId != null) "Primary storage account updated." else "Primary account cleared.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Failed to update primary account.", isError = true) }
        }
    }

    fun disconnectAccount(account: StorageAccountDoc) {
        viewModelScope.launch {
            oAuthManager.revokeAndClear(account.id)
            firestoreRepo.disconnectAccountPreservingMetadata(account.id, account.googleEmail)
                .onSuccess { showBanner("Disconnected ${account.googleEmail}. File metadata was preserved.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Disconnect failed.", isError = true) }
        }
    }

    // --- Settings & Audit ---
    fun updateRoutingStrategy(strategy: RoutingStrategy) {
        viewModelScope.launch {
            firestoreRepo.updateRoutingStrategy(strategy)
                .onSuccess { showBanner("Routing strategy set to ${strategy.label}.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Failed to update strategy.", isError = true) }
        }
    }

    fun clearAuditLogs() {
        viewModelScope.launch {
            firestoreRepo.clearAllAuditLogs()
                .onSuccess { showBanner("Audit log cleared.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Failed to clear audit log.", isError = true) }
        }
    }

    // --- Uploads ---
    fun enqueueUpload(
        uris: List<Uri>,
        manualAccountId: String?,
        targetFolderId: String?
    ) {
        val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
        val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
        val profile = (profileState.value as? DataState.Success)?.data
        val strategy = profile?.strategy ?: RoutingStrategy.AUTOMATIC
        val targetFolder = targetFolderId?.let { id -> folders.firstOrNull { it.id == id } }
        val effectiveAccountId = manualAccountId ?: targetFolder?.storageAccountId

        for (uri in uris) {
            uploadManager.enqueueUpload(
                scope = viewModelScope,
                userId = currentUserId,
                contentUri = uri,
                accounts = accounts,
                strategy = if (!effectiveAccountId.isNullOrBlank()) RoutingStrategy.MANUAL else strategy,
                primaryAccountId = profile?.primaryAccountId,
                manualAccountId = effectiveAccountId,
                targetFolderId = targetFolder?.id,
                targetProviderFolderId = targetFolder?.providerFolderId,
                targetVirtualFolderPath = targetFolder?.virtualPath ?: "/",
                onDuplicateDetected = { msg -> showBanner(msg, isError = true) },
                onRoutingRejected = { msg -> showBanner(msg, isError = true) }
            )
        }
    }

    fun retryUpload(session: UploadSessionDoc) {
        val email = session.targetAccountEmail ?: "Google Drive"
        uploadManager.retryUpload(viewModelScope, session.id, email)
    }

    fun pauseUpload(sessionId: String) = uploadManager.pauseUpload(viewModelScope, sessionId)
    fun cancelUpload(sessionId: String) = uploadManager.cancelUpload(viewModelScope, sessionId)

    // --- Folders & File Mutations (Real Google Drive API v3 + Firestore sync) ---
    fun createFolder(name: String, targetAccountId: String?, parentFolderId: String?) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            showBanner("Folder name cannot be empty.", isError = true)
            return
        }
        viewModelScope.launch {
            val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
            val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
            val parentFolder = parentFolderId?.let { id -> folders.firstOrNull { it.id == id } }
            val resolvedAccountId = parentFolder?.storageAccountId
                ?: targetAccountId
                ?: accounts.firstOrNull { it.accountStatus == AccountStatus.READY }?.id
                ?: run {
                    showBanner("Connect a ready Google Drive account before creating folders.", isError = true)
                    return@launch
                }
            val token = oAuthManager.getValidAccessToken(resolvedAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val parents = parentFolder?.providerFolderId?.let { listOf(it) }
            val resp = NetworkClient.driveApi.createFolder(
                bearer = "Bearer $token",
                body = DriveCreateFolderRequest(name = cleanName, parents = parents)
            )
            val created = resp.body()
            if (!resp.isSuccessful || created?.id.isNullOrBlank()) {
                showBanner("Drive folder creation failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val parentPath = parentFolder?.virtualPath?.trimEnd('/') ?: ""
            val vPath = "$parentPath/$cleanName"
            val docId = deterministicDocId("fld", resolvedAccountId, created.id)
            firestoreRepo.upsertFoldersBatch(
                listOf(
                    VirtualFolderDoc(
                        id = docId,
                        userId = currentUserId,
                        storageAccountId = resolvedAccountId,
                        providerFolderId = created.id,
                        name = cleanName,
                        parentFolderId = parentFolder?.id,
                        providerParentId = parentFolder?.providerFolderId,
                        virtualPath = vPath,
                        trashed = false
                    )
                )
            ).onSuccess {
                firestoreRepo.logAudit("FOLDER_CREATED", AuditSeverity.INFO, "Created folder '$cleanName'.", accountId = resolvedAccountId)
                showBanner("Created folder '$cleanName'.")
            }.onFailure {
                showBanner(it.localizedMessage ?: "Failed to save folder metadata.", isError = true)
            }
        }
    }

    fun renameFile(file: UnifiedFileDoc, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(file.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.updateFile(
                bearer = "Bearer $token",
                fileId = file.providerFileId,
                body = DriveUpdateFileRequest(name = clean)
            )
            if (!resp.isSuccessful) {
                showBanner("Rename failed on Google Drive (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val parentPath = file.virtualPath.substringBeforeLast("/", "")
            val updatedPath = if (parentPath.isEmpty()) "/$clean" else "$parentPath/$clean"
            firestoreRepo.updateFileMetadata(file.id, name = clean, virtualPath = updatedPath)
                .onSuccess {
                    firestoreRepo.logAudit("FILE_RENAMED", AuditSeverity.INFO, "Renamed '${file.name}' to '$clean'.", file.storageAccountId, file.id)
                    showBanner("Renamed to '$clean'.")
                }
        }
    }

    fun renameFolder(folder: VirtualFolderDoc, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(folder.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.updateFile(
                bearer = "Bearer $token",
                fileId = folder.providerFolderId,
                body = DriveUpdateFileRequest(name = clean)
            )
            if (!resp.isSuccessful) {
                showBanner("Folder rename failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val allFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
                .map { if (it.id == folder.id) it.copy(name = clean) else it }
            val paths = VirtualPathReconstructor.buildFolderPaths(allFolders.filter { it.storageAccountId == folder.storageAccountId })
            val newPath = paths[folder.providerFolderId] ?: "/$clean"
            firestoreRepo.updateFolderMetadata(folder.id, name = clean, virtualPath = newPath)
                .onSuccess {
                    firestoreRepo.logAudit("FOLDER_RENAMED", AuditSeverity.INFO, "Renamed folder '${folder.name}' to '$clean'.", folder.storageAccountId)
                    showBanner("Renamed folder to '$clean'.")
                }
        }
    }

    fun moveFileToFolder(file: UnifiedFileDoc, targetFolder: VirtualFolderDoc?) {
        if (targetFolder != null && targetFolder.storageAccountId != file.storageAccountId) {
            showBanner("Cross-account move requires downloading and re-uploading. Select a folder in the same Google Drive account.", isError = true)
            return
        }
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(file.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.updateFile(
                bearer = "Bearer $token",
                fileId = file.providerFileId,
                body = DriveUpdateFileRequest(),
                addParents = targetFolder?.providerFolderId,
                removeParents = file.providerParentId
            )
            if (!resp.isSuccessful) {
                showBanner("Move failed on Google Drive (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val newPath = if (targetFolder == null) "/${file.name}" else "${targetFolder.virtualPath.trimEnd('/')}/${file.name}"
            firestoreRepo.updateFileMetadata(
                fileId = file.id,
                folderId = targetFolder?.id,
                providerParentId = targetFolder?.providerFolderId,
                updateParent = true,
                virtualPath = newPath
            ).onSuccess {
                firestoreRepo.logAudit("FILE_MOVED", AuditSeverity.INFO, "Moved '${file.name}' to ${newPath}.", file.storageAccountId, file.id)
                showBanner("Moved '${file.name}'.")
            }
        }
    }

    fun setFileTrashed(file: UnifiedFileDoc, trashed: Boolean) {
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(file.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.updateFile(
                bearer = "Bearer $token",
                fileId = file.providerFileId,
                body = DriveUpdateFileRequest(trashed = trashed)
            )
            if (!resp.isSuccessful) {
                showBanner("Drive update failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            firestoreRepo.updateFileMetadata(file.id, trashed = trashed)
                .onSuccess {
                    val action = if (trashed) "FILE_TRASHED" else "FILE_RESTORED"
                    val msg = if (trashed) "Moved '${file.name}' to Trash." else "Restored '${file.name}'."
                    firestoreRepo.logAudit(action, AuditSeverity.INFO, msg, file.storageAccountId, file.id)
                    showBanner(msg)
                }
        }
    }

    fun setFolderTrashed(folder: VirtualFolderDoc, trashed: Boolean) {
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(folder.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.updateFile(
                bearer = "Bearer $token",
                fileId = folder.providerFolderId,
                body = DriveUpdateFileRequest(trashed = trashed)
            )
            if (!resp.isSuccessful) {
                showBanner("Drive folder update failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            firestoreRepo.updateFolderMetadata(folder.id, trashed = trashed)
                .onSuccess {
                    showBanner(if (trashed) "Moved folder '${folder.name}' to Trash." else "Restored folder '${folder.name}'.")
                }
        }
    }

    fun permanentlyDeleteFile(file: UnifiedFileDoc) {
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(file.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.deleteFilePermanently("Bearer $token", file.providerFileId)
            if (!resp.isSuccessful && resp.code() != 404) {
                showBanner("Permanent delete failed on Google Drive (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            firestoreRepo.deleteFileDoc(file.id)
                .onSuccess {
                    firestoreRepo.logAudit("FILE_DELETED_PERMANENT", AuditSeverity.WARNING, "Permanently deleted '${file.name}'.", file.storageAccountId, file.id)
                    showBanner("Permanently deleted '${file.name}'.")
                }
        }
    }

    fun permanentlyDeleteFolder(folder: VirtualFolderDoc) {
        viewModelScope.launch {
            val token = oAuthManager.getValidAccessToken(folder.storageAccountId).getOrElse {
                showBanner(it.localizedMessage ?: "Account authorization required.", isError = true)
                return@launch
            }
            val resp = NetworkClient.driveApi.deleteFilePermanently("Bearer $token", folder.providerFolderId)
            if (!resp.isSuccessful && resp.code() != 404) {
                showBanner("Permanent folder delete failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            firestoreRepo.deleteFolderDoc(folder.id)
                .onSuccess {
                    firestoreRepo.logAudit("FOLDER_DELETED_PERMANENT", AuditSeverity.WARNING, "Permanently deleted folder '${folder.name}'.", folder.storageAccountId)
                    showBanner("Permanently deleted folder '${folder.name}'.")
                }
        }
    }

    fun downloadFileToUri(file: UnifiedFileDoc, destinationUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val token = oAuthManager.getValidAccessToken(file.storageAccountId).getOrElse {
                withContext(Dispatchers.Main) { showBanner(it.localizedMessage ?: "Authorization required.", isError = true) }
                return@launch
            }
            val resp = if (file.mimeType.startsWith("application/vnd.google-apps.")) {
                NetworkClient.driveApi.exportGoogleDoc("Bearer $token", file.providerFileId, "application/pdf")
            } else {
                NetworkClient.driveApi.downloadFile("Bearer $token", file.providerFileId)
            }
            if (!resp.isSuccessful) {
                withContext(Dispatchers.Main) { showBanner("Download failed (HTTP ${resp.code()}).", isError = true) }
                return@launch
            }
            try {
                val body = resp.body() ?: throw IllegalStateException("Empty file stream.")
                appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    body.byteStream().use { input -> input.copyTo(out) }
                } ?: throw IllegalStateException("Could not open destination file.")
                firestoreRepo.logAudit("FILE_DOWNLOADED", AuditSeverity.INFO, "Downloaded '${file.name}'.", file.storageAccountId, file.id)
                withContext(Dispatchers.Main) { showBanner("Saved '${file.name}'.") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showBanner(e.localizedMessage ?: "Failed to save file.", isError = true) }
            }
        }
    }
}
