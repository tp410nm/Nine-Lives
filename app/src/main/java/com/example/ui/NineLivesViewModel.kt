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
import com.example.data.model.DRIVE_FOLDER_MIME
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
import com.example.data.security.GuestSessionStore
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
import retrofit2.Response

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
    val isLocalGuest: Boolean = false,
    private val guestStore: GuestSessionStore,
    private val firestoreRepo: NineLivesFirestoreRepository?,
    val oAuthManager: GoogleOAuthManager,
    private val vault: CredentialVault,
    private val database: NineLivesDatabase
) : ViewModel() {

    private val syncEngine = firestoreRepo?.let {
        DriveSyncEngine(
            firestoreRepo = it,
            dao = database.dao(),
            oAuthManager = oAuthManager
        )
    }

    private val uploadManager = firestoreRepo?.let {
        UploadManager(
            context = appContext,
            dao = database.dao(),
            firestoreRepo = it,
            oAuthManager = oAuthManager
        )
    }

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

    private val localGuestProfileFlow = MutableStateFlow<DataState<UserProfileDoc?>>(
        DataState.Success(
            UserProfileDoc(
                id = currentUserId,
                userId = currentUserId,
                email = "Guest mode",
                displayName = "Guest",
                routingStrategy = guestStore.localRoutingStrategy.name
            )
        )
    )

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
        firestoreRepo?.observeProfile()?.toDataState("Failed to load profile.")
            ?: localGuestProfileFlow.asStateFlow()

    val accountsState: StateFlow<DataState<List<StorageAccountDoc>>> =
        firestoreRepo?.observeAccounts()?.toDataState("Failed to load Drives.")
            ?: MutableStateFlow<DataState<List<StorageAccountDoc>>>(DataState.Success(emptyList())).asStateFlow()

    val foldersState: StateFlow<DataState<List<VirtualFolderDoc>>> =
        firestoreRepo?.observeFolders()?.toDataState("Failed to load folders.")
            ?: MutableStateFlow<DataState<List<VirtualFolderDoc>>>(DataState.Success(emptyList())).asStateFlow()

    val filesState: StateFlow<DataState<List<UnifiedFileDoc>>> =
        firestoreRepo?.observeFiles()?.toDataState("Failed to load files.")
            ?: MutableStateFlow<DataState<List<UnifiedFileDoc>>>(DataState.Success(emptyList())).asStateFlow()

    val uploadsState: StateFlow<DataState<List<UploadSessionDoc>>> =
        firestoreRepo?.observeUploadSessions()?.toDataState("Failed to load uploads.")
            ?: MutableStateFlow<DataState<List<UploadSessionDoc>>>(DataState.Success(emptyList())).asStateFlow()

    val auditLogsState: StateFlow<DataState<List<AuditLogDoc>>> =
        firestoreRepo?.observeAuditLogs()?.toDataState("Failed to load logs.")
            ?: MutableStateFlow<DataState<List<AuditLogDoc>>>(DataState.Success(emptyList())).asStateFlow()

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
        if (!isLocalGuest && firestoreRepo != null) {
            viewModelScope.launch {
                firestoreRepo.ensureUserProfile().onFailure { err ->
                    showBanner(err.localizedMessage ?: "Profile init failed.", isError = true)
                }
            }
        }
    }

    fun syncProfileAfterGoogleLink() {
        if (firestoreRepo == null) return
        viewModelScope.launch {
            firestoreRepo.ensureUserProfile().onFailure { err ->
                showBanner(err.localizedMessage ?: "Profile sync failed.", isError = true)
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
    fun setSelectedAccountFilter(accountId: String?) {
        _selectedAccountFilterId.value = accountId
        val activeFolderId = _currentFolderId.value
        if (accountId != null && activeFolderId != null) {
            val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
            val folder = folders.firstOrNull { it.id == activeFolderId }
            if (folder == null || folder.storageAccountId != accountId) {
                _currentFolderId.value = null
            }
        }
    }
    fun setSortOption(option: FileSortOption) { _sortOption.value = option }
    fun toggleGridView() { _isGridView.value = !_isGridView.value }
    fun setAuditSeverityFilter(severity: AuditSeverity?) { _auditSeverityFilter.value = severity }

    // --- Account OAuth & Management ---
    fun startConnectGoogleDrive(reconnectAccountId: String? = null): Intent? {
        if (isLocalGuest || firestoreRepo == null) {
            showBanner("Connect Google account first.", isError = true)
            return null
        }
        val currentAccounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
        if (reconnectAccountId == null && currentAccounts.size >= MAX_CONNECTED_ACCOUNTS) {
            showBanner("Max $MAX_CONNECTED_ACCOUNTS Drives reached.", isError = true)
            return null
        }
        return oAuthManager.buildAuthorizationIntent(reconnectAccountId, userId = currentUserId)
            .onFailure { showBanner(it.localizedMessage ?: "OAuth not configured.", isError = true) }
            .getOrNull()
    }

    fun handleOAuthRedirect(uri: Uri) {
        val repo = firestoreRepo ?: run {
            showBanner("Connect Google account first.", isError = true)
            return
        }
        viewModelScope.launch {
            showBanner("Connecting Drive...")
            val result = oAuthManager.handleRedirectUri(uri)
            result.onSuccess { connected ->
                if (connected.userId.isNotBlank() && connected.userId != currentUserId) {
                    showBanner("OAuth session belongs to another user.", isError = true)
                    return@launch
                }
                val existingAccounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
                val matchByEmail = existingAccounts.firstOrNull {
                    it.googleEmail.equals(connected.email, ignoreCase = true)
                }

                // Prevent accidentally overwriting a different account on reconnect
                val reconnectId = connected.reconnectAccountId
                if (reconnectId != null) {
                    val target = existingAccounts.firstOrNull { it.id == reconnectId }
                    if (target != null && !target.googleEmail.equals(connected.email, ignoreCase = true)) {
                        showBanner("Wrong account. Pick ${target.googleEmail}.", isError = true)
                        return@launch
                    }
                } else if (matchByEmail == null && existingAccounts.size >= MAX_CONNECTED_ACCOUNTS) {
                    showBanner("Max $MAX_CONNECTED_ACCOUNTS Drives reached.", isError = true)
                    return@launch
                }

                val accountId = reconnectId
                    ?: matchByEmail?.id
                    ?: deterministicDocId("acc", currentUserId, connected.googleAccountKey)
                val isBrandNew = existingAccounts.none { it.id == accountId }
                val color = matchByEmail?.accountColor
                    ?: AccountPaletteHex[existingAccounts.size % AccountPaletteHex.size]

                // Save tokens strictly inside encrypted local Android Keystore AES-256-GCM vault
                vault.saveTokens(accountId, connected.tokens)

                repo.upsertConnectedAccount(
                    accountId = accountId,
                    googleEmail = connected.email,
                    displayName = connected.displayName,
                    avatarUrl = connected.avatarUrl,
                    accountColor = color,
                    makePrimaryIfFirst = true
                ).onSuccess {
                    showBanner("Connected ${connected.email}. Syncing...")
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
                    if (isBrandNew) vault.removeTokens(accountId)
                    showBanner(err.localizedMessage ?: "Failed to save Drive.", isError = true)
                }
            }.onFailure { err ->
                showBanner(err.localizedMessage ?: "Drive connection failed.", isError = true)
            }
        }
    }

    fun syncAccount(account: StorageAccountDoc, forceFull: Boolean = false) {
        val engine = syncEngine ?: return
        if (account.id in _syncingAccountIds.value) return
        viewModelScope.launch {
            _syncingAccountIds.value = _syncingAccountIds.value + account.id
            try {
                val existingFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
                engine.syncAccount(
                    userId = currentUserId,
                    account = account,
                    existingFolders = existingFolders,
                    forceFullSync = forceFull
                ).onSuccess { summary ->
                    showBanner("Synced ${summary.email}: ${summary.filesUpserted} files, ${summary.foldersUpserted} folders.")
                }.onFailure { err ->
                    showBanner("Sync error: ${err.localizedMessage ?: "Failed"}", isError = true)
                }
            } finally {
                _syncingAccountIds.value = _syncingAccountIds.value - account.id
            }
        }
    }

    fun syncAllAccounts() {
        val engine = syncEngine ?: return
        if (_isSyncingAll.value) return
        val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
            .filter { it.accountStatus != AccountStatus.DISCONNECTED }
        if (accounts.isEmpty()) {
            showBanner("No active Drives to sync.", isError = true)
            return
        }
        viewModelScope.launch {
            _isSyncingAll.value = true
            try {
                var ok = 0
                var fail = 0
                for (account in accounts) {
                    if (account.id in _syncingAccountIds.value) continue
                    _syncingAccountIds.value = _syncingAccountIds.value + account.id
                    try {
                        val existingFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
                        val res = engine.syncAccount(currentUserId, account, existingFolders)
                        if (res.isSuccess) ok++ else fail++
                    } finally {
                        _syncingAccountIds.value = _syncingAccountIds.value - account.id
                    }
                }
                showBanner(
                    text = "Synced $ok" + if (fail > 0) ", $fail failed." else ".",
                    isError = fail > 0 && ok == 0
                )
            } finally {
                _isSyncingAll.value = false
            }
        }
    }

    fun refreshQuota(account: StorageAccountDoc) {
        val engine = syncEngine ?: return
        viewModelScope.launch {
            engine.refreshQuota(account)
                .onSuccess { showBanner("Quota verified.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Quota refresh failed.", isError = true) }
        }
    }

    fun setPrimaryAccount(accountId: String?) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            repo.setPrimaryAccount(accountId)
                .onSuccess { showBanner(if (accountId != null) "Primary Drive set." else "Primary cleared.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Failed to update primary.", isError = true) }
        }
    }

    fun disconnectAccount(account: StorageAccountDoc) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            oAuthManager.revokeAndClear(account.id)
            repo.disconnectAccountPreservingMetadata(account.id, account.googleEmail)
                .onSuccess { showBanner("Disconnected ${account.googleEmail}.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Disconnect failed.", isError = true) }
        }
    }

    // --- Settings & Audit ---
    fun updateRoutingStrategy(strategy: RoutingStrategy) {
        if (isLocalGuest || firestoreRepo == null) {
            guestStore.localRoutingStrategy = strategy
            localGuestProfileFlow.value = DataState.Success(
                UserProfileDoc(
                    id = currentUserId,
                    userId = currentUserId,
                    email = "Guest mode",
                    displayName = "Guest",
                    routingStrategy = strategy.name
                )
            )
            showBanner("Routing: ${strategy.label}.")
            return
        }
        viewModelScope.launch {
            firestoreRepo.updateRoutingStrategy(strategy)
                .onSuccess { showBanner("Routing: ${strategy.label}.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Update failed.", isError = true) }
        }
    }

    fun clearAuditLogs() {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            repo.clearAllAuditLogs()
                .onSuccess { showBanner("Logs cleared.") }
                .onFailure { err -> showBanner(err.localizedMessage ?: "Clear failed.", isError = true) }
        }
    }

    // --- Uploads ---
    fun enqueueUpload(
        uris: List<Uri>,
        manualAccountId: String?,
        targetFolderId: String?
    ) {
        val manager = uploadManager ?: run {
            showBanner("Connect Google account first.", isError = true)
            return
        }
        val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
        val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
        val profile = (profileState.value as? DataState.Success)?.data
        val strategy = profile?.strategy ?: RoutingStrategy.AUTOMATIC
        val rawFolder = targetFolderId?.let { id -> folders.firstOrNull { it.id == id } }
        // Prevent pinning a folder from a different Drive when user manually picks another account
        val targetFolder = if (manualAccountId != null && rawFolder?.storageAccountId != manualAccountId) {
            null
        } else {
            rawFolder
        }
        val effectiveAccountId = manualAccountId ?: targetFolder?.storageAccountId

        for (uri in uris) {
            manager.enqueueUpload(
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
        val manager = uploadManager ?: return
        val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
        val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
        val email = session.targetAccountEmail?.takeIf { it.contains("@") }
            ?: accounts.firstOrNull { it.id == session.targetAccountId }?.googleEmail
        val folderPath = session.targetFolderId?.let { id ->
            folders.firstOrNull { it.id == id }?.virtualPath
        } ?: "/"
        manager.retryUpload(viewModelScope, session.id, email, folderPath)
    }

    fun pauseUpload(sessionId: String) { uploadManager?.pauseUpload(viewModelScope, sessionId) }
    fun cancelUpload(sessionId: String) { uploadManager?.cancelUpload(viewModelScope, sessionId) }

    // --- Safe Drive Call Helper ---
    private suspend fun <T> executeDriveCall(
        accountId: String,
        actionLabel: String,
        block: suspend (bearer: String) -> Response<T>
    ): Response<T>? {
        val token = oAuthManager.getValidAccessToken(accountId).getOrElse { err ->
            if (err is GoogleOAuthManager.ReauthRequiredException) {
                firestoreRepo?.updateAccountStatus(accountId, AccountStatus.NEEDS_REAUTH, errorMessage = err.message)
            }
            withContext(Dispatchers.Main) {
                showBanner(err.localizedMessage ?: "Auth required.", isError = true)
            }
            return null
        }
        val resp = try {
            block("Bearer $token")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                showBanner(e.localizedMessage ?: "$actionLabel failed (network).", isError = true)
            }
            return null
        }
        if (resp.code() == 401) {
            firestoreRepo?.updateAccountStatus(accountId, AccountStatus.NEEDS_REAUTH, errorMessage = "Reconnect this Drive.")
            withContext(Dispatchers.Main) {
                showBanner("Drive auth expired. Reconnect.", isError = true)
            }
            return null
        }
        if (resp.code() == 429) {
            firestoreRepo?.updateAccountStatus(accountId, AccountStatus.RATE_LIMITED, errorMessage = "Rate limited (429).")
            withContext(Dispatchers.Main) {
                showBanner("Rate limited. Try shortly.", isError = true)
            }
            return null
        }
        return resp
    }

    // --- Folders & File Mutations (Real Google Drive API v3 + Firestore sync) ---
    fun createFolder(name: String, targetAccountId: String?, parentFolderId: String?) {
        val repo = firestoreRepo ?: run {
            showBanner("Connect Google account first.", isError = true)
            return
        }
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            showBanner("Name required.", isError = true)
            return
        }
        viewModelScope.launch {
            val accounts = (accountsState.value as? DataState.Success)?.data.orEmpty()
            val folders = (foldersState.value as? DataState.Success)?.data.orEmpty()
            val profile = (profileState.value as? DataState.Success)?.data
            val parentFolder = parentFolderId?.let { id -> folders.firstOrNull { it.id == id } }
            val resolvedAccountId = parentFolder?.storageAccountId
                ?: targetAccountId
                ?: accounts.firstOrNull {
                    it.accountStatus == AccountStatus.READY &&
                        (it.id == profile?.primaryAccountId ||
                            (profile?.primaryAccountId.isNullOrBlank() && it.primaryAccount))
                }?.id
                ?: accounts.firstOrNull { it.accountStatus == AccountStatus.READY }?.id
                ?: run {
                    showBanner("Connect a ready Drive first.", isError = true)
                    return@launch
                }
            val parents = parentFolder?.providerFolderId?.let { listOf(it) }
            val resp = executeDriveCall(resolvedAccountId, "Create folder") { bearer ->
                NetworkClient.driveApi.createFolder(
                    bearer = bearer,
                    body = DriveCreateFolderRequest(name = cleanName, parents = parents)
                )
            } ?: return@launch
            val created = resp.body()
            if (!resp.isSuccessful || created?.id.isNullOrBlank()) {
                showBanner("Create failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val parentPath = parentFolder?.virtualPath?.trimEnd('/') ?: ""
            val safeSegment = VirtualPathReconstructor.sanitizeSegment(cleanName)
            val vPath = (if (parentPath.isEmpty()) "/$safeSegment" else "$parentPath/$safeSegment").take(2048)
            val docId = deterministicDocId("fld", resolvedAccountId, created.id)
            repo.upsertFoldersBatch(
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
                repo.logAudit("FOLDER_CREATED", AuditSeverity.INFO, "Created folder '$cleanName'.", accountId = resolvedAccountId)
                showBanner("Created '$cleanName'.")
            }.onFailure {
                showBanner(it.localizedMessage ?: "Failed to save folder.", isError = true)
            }
        }
    }

    fun renameFile(file: UnifiedFileDoc, newName: String) {
        val repo = firestoreRepo ?: return
        val clean = newName.trim()
        if (clean.isEmpty() || clean == file.name) return
        viewModelScope.launch {
            val resp = executeDriveCall(file.storageAccountId, "Rename") { bearer ->
                NetworkClient.driveApi.updateFile(
                    bearer = bearer,
                    fileId = file.providerFileId,
                    body = DriveUpdateFileRequest(name = clean)
                )
            } ?: return@launch
            if (!resp.isSuccessful) {
                showBanner("Rename failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val parentPath = file.virtualPath.substringBeforeLast("/", "")
            val safeSegment = VirtualPathReconstructor.sanitizeSegment(clean)
            val updatedPath = (if (parentPath.isEmpty()) "/$safeSegment" else "$parentPath/$safeSegment").take(2048)
            repo.updateFileMetadata(file.id, name = clean, virtualPath = updatedPath)
                .onSuccess {
                    repo.logAudit("FILE_RENAMED", AuditSeverity.INFO, "Renamed '${file.name}' -> '$clean'.", file.storageAccountId, file.id)
                    showBanner("Renamed.")
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata update failed.", isError = true)
                }
        }
    }

    fun renameFolder(folder: VirtualFolderDoc, newName: String) {
        val repo = firestoreRepo ?: return
        val clean = newName.trim()
        if (clean.isEmpty() || clean == folder.name) return
        viewModelScope.launch {
            val resp = executeDriveCall(folder.storageAccountId, "Rename folder") { bearer ->
                NetworkClient.driveApi.updateFile(
                    bearer = bearer,
                    fileId = folder.providerFolderId,
                    body = DriveUpdateFileRequest(name = clean)
                )
            } ?: return@launch
            if (!resp.isSuccessful) {
                showBanner("Rename failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val accountFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
                .filter { it.storageAccountId == folder.storageAccountId }
            val oldPaths = VirtualPathReconstructor.buildFolderPaths(accountFolders)
            val updatedFolders = accountFolders.map { if (it.id == folder.id) it.copy(name = clean) else it }
            val newPaths = VirtualPathReconstructor.buildFolderPaths(updatedFolders)
            val newPath = newPaths[folder.providerFolderId] ?: "/$clean"

            repo.updateFolderMetadata(folder.id, name = clean, virtualPath = newPath)
                .onSuccess {
                    // Cascade updated virtual paths to descendants and files inside this folder
                    val descendantFolderUpdates = updatedFolders
                        .filter { it.id != folder.id && oldPaths[it.providerFolderId] != newPaths[it.providerFolderId] }
                        .associate { it.id to (newPaths[it.providerFolderId] ?: "/${it.name}") }
                    val accountFiles = (filesState.value as? DataState.Success)?.data.orEmpty()
                        .filter { it.storageAccountId == folder.storageAccountId }
                    val fileUpdates = mutableMapOf<String, String>()
                    for (f in accountFiles) {
                        val updatedFilePath = VirtualPathReconstructor.buildFilePath(f.name, f.providerParentId, newPaths)
                        if (updatedFilePath != f.virtualPath && f.providerParentId != null &&
                            oldPaths[f.providerParentId] != newPaths[f.providerParentId]
                        ) {
                            fileUpdates[f.id] = updatedFilePath
                        }
                    }
                    repo.updateVirtualPathsBatch(descendantFolderUpdates, fileUpdates)
                    repo.logAudit("FOLDER_RENAMED", AuditSeverity.INFO, "Renamed folder '${folder.name}' -> '$clean'.", folder.storageAccountId)
                    showBanner("Renamed.")
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata update failed.", isError = true)
                }
        }
    }

    fun moveFileToFolder(file: UnifiedFileDoc, targetFolder: VirtualFolderDoc?) {
        val repo = firestoreRepo ?: return
        if (targetFolder?.id == file.folderId) return
        if (targetFolder != null && targetFolder.storageAccountId != file.storageAccountId) {
            showBanner("Pick a folder on the same Drive.", isError = true)
            return
        }
        viewModelScope.launch {
            val addParent = targetFolder?.providerFolderId ?: if (!file.providerParentId.isNullOrBlank()) "root" else null
            val removeParent = file.providerParentId?.takeIf { it.isNotBlank() && it != addParent }
            val resp = executeDriveCall(file.storageAccountId, "Move") { bearer ->
                NetworkClient.driveApi.updateFile(
                    bearer = bearer,
                    fileId = file.providerFileId,
                    body = DriveUpdateFileRequest(),
                    addParents = addParent,
                    removeParents = removeParent
                )
            } ?: return@launch
            if (!resp.isSuccessful) {
                showBanner("Move failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            val safeSegment = VirtualPathReconstructor.sanitizeSegment(file.name)
            val newPath = (if (targetFolder == null) "/$safeSegment" else "${targetFolder.virtualPath.trimEnd('/')}/$safeSegment").take(2048)
            val newProviderParentId = resp.body()?.parents?.firstOrNull() ?: targetFolder?.providerFolderId
            repo.updateFileMetadata(
                fileId = file.id,
                folderId = targetFolder?.id,
                providerParentId = newProviderParentId,
                updateParent = true,
                virtualPath = newPath
            ).onSuccess {
                repo.logAudit("FILE_MOVED", AuditSeverity.INFO, "Moved '${file.name}' -> $newPath.", file.storageAccountId, file.id)
                showBanner("Moved.")
            }.onFailure {
                showBanner(it.localizedMessage ?: "Metadata update failed.", isError = true)
            }
        }
    }

    fun setFileTrashed(file: UnifiedFileDoc, trashed: Boolean) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            val resp = executeDriveCall(file.storageAccountId, "Trash update") { bearer ->
                NetworkClient.driveApi.updateFile(
                    bearer = bearer,
                    fileId = file.providerFileId,
                    body = DriveUpdateFileRequest(trashed = trashed)
                )
            } ?: return@launch
            if (!resp.isSuccessful) {
                showBanner("Update failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            repo.updateFileMetadata(file.id, trashed = trashed)
                .onSuccess {
                    val action = if (trashed) "FILE_TRASHED" else "FILE_RESTORED"
                    val msg = if (trashed) "Moved to Trash." else "Restored."
                    repo.logAudit(action, AuditSeverity.INFO, "$msg '${file.name}'", file.storageAccountId, file.id)
                    showBanner(msg)
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata update failed.", isError = true)
                }
        }
    }

    fun setFolderTrashed(folder: VirtualFolderDoc, trashed: Boolean) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            val resp = executeDriveCall(folder.storageAccountId, "Folder update") { bearer ->
                NetworkClient.driveApi.updateFile(
                    bearer = bearer,
                    fileId = folder.providerFolderId,
                    body = DriveUpdateFileRequest(trashed = trashed)
                )
            } ?: return@launch
            if (!resp.isSuccessful) {
                showBanner("Update failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            repo.updateFolderMetadata(folder.id, trashed = trashed)
                .onSuccess {
                    if (trashed && _currentFolderId.value == folder.id) {
                        _currentFolderId.value = folder.parentFolderId
                    }
                    showBanner(if (trashed) "Moved to Trash." else "Restored.")
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata update failed.", isError = true)
                }
        }
    }

    fun permanentlyDeleteFile(file: UnifiedFileDoc) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            val resp = executeDriveCall(file.storageAccountId, "Delete") { bearer ->
                NetworkClient.driveApi.deleteFilePermanently(bearer, file.providerFileId)
            } ?: return@launch
            if (!resp.isSuccessful && resp.code() != 404) {
                showBanner("Delete failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            repo.deleteFileDoc(file.id)
                .onSuccess {
                    repo.logAudit("FILE_DELETED_PERMANENT", AuditSeverity.WARNING, "Deleted '${file.name}'.", file.storageAccountId, file.id)
                    showBanner("Deleted.")
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata delete failed.", isError = true)
                }
        }
    }

    fun permanentlyDeleteFolder(folder: VirtualFolderDoc) {
        val repo = firestoreRepo ?: return
        viewModelScope.launch {
            val resp = executeDriveCall(folder.storageAccountId, "Delete folder") { bearer ->
                NetworkClient.driveApi.deleteFilePermanently(bearer, folder.providerFolderId)
            } ?: return@launch
            if (!resp.isSuccessful && resp.code() != 404) {
                showBanner("Delete failed (HTTP ${resp.code()}).", isError = true)
                return@launch
            }
            // Google Drive deletes descendants when deleting a folder; clean up matching Firestore metadata.
            val accountFolders = (foldersState.value as? DataState.Success)?.data.orEmpty()
                .filter { it.storageAccountId == folder.storageAccountId }
            val folderIdSet = linkedSetOf(folder.id)
            val providerFolderIdSet = linkedSetOf(folder.providerFolderId)
            val queue = ArrayDeque<Pair<String, String>>()
            queue.add(folder.id to folder.providerFolderId)
            while (queue.isNotEmpty()) {
                val (curId, curProviderId) = queue.removeFirst()
                for (child in accountFolders) {
                    if (child.id !in folderIdSet &&
                        (child.parentFolderId == curId ||
                            (!child.providerParentId.isNullOrBlank() && child.providerParentId == curProviderId))
                    ) {
                        folderIdSet.add(child.id)
                        providerFolderIdSet.add(child.providerFolderId)
                        queue.add(child.id to child.providerFolderId)
                    }
                }
            }
            val childFileIds = (filesState.value as? DataState.Success)?.data.orEmpty()
                .filter { f ->
                    f.folderId in folderIdSet ||
                        (f.storageAccountId == folder.storageAccountId &&
                            !f.providerParentId.isNullOrBlank() &&
                            f.providerParentId in providerFolderIdSet)
                }
                .map { it.id }
            repo.deleteDocsBatch(folderIdSet.toList(), childFileIds)
                .onSuccess {
                    if (_currentFolderId.value in folderIdSet) _currentFolderId.value = null
                    repo.logAudit("FOLDER_DELETED_PERMANENT", AuditSeverity.WARNING, "Deleted folder '${folder.name}'.", folder.storageAccountId)
                    showBanner("Deleted.")
                }
                .onFailure {
                    showBanner(it.localizedMessage ?: "Metadata delete failed.", isError = true)
                }
        }
    }

    fun downloadFileToUri(file: UnifiedFileDoc, destinationUri: Uri) {
        val repo = firestoreRepo
        if (file.mimeType == DRIVE_FOLDER_MIME ||
            file.mimeType == "application/vnd.google-apps.form" ||
            file.mimeType == "application/vnd.google-apps.map" ||
            file.mimeType == "application/vnd.google-apps.shortcut" ||
            file.mimeType == "application/vnd.google-apps.site"
        ) {
            showBanner("This item cannot be downloaded.", isError = true)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val resp = executeDriveCall(file.storageAccountId, "Download") { bearer ->
                if (file.mimeType.startsWith("application/vnd.google-apps.")) {
                    NetworkClient.driveApi.exportGoogleDoc(bearer, file.providerFileId, "application/pdf")
                } else {
                    NetworkClient.driveApi.downloadFile(bearer, file.providerFileId)
                }
            } ?: return@launch
            if (!resp.isSuccessful) {
                withContext(Dispatchers.Main) { showBanner("Download failed (HTTP ${resp.code()}).", isError = true) }
                return@launch
            }
            try {
                val body = resp.body() ?: throw IllegalStateException("Empty stream.")
                body.use { responseBody ->
                    appContext.contentResolver.openOutputStream(destinationUri)?.use { out ->
                        responseBody.byteStream().use { input -> input.copyTo(out) }
                    } ?: throw IllegalStateException("Cannot write destination.")
                }
                repo?.logAudit("FILE_DOWNLOADED", AuditSeverity.INFO, "Saved '${file.name}'.", file.storageAccountId, file.id)
                withContext(Dispatchers.Main) { showBanner("Saved.") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { showBanner(e.localizedMessage ?: "Save failed.", isError = true) }
            }
        }
    }
}
