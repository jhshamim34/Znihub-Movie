package com.example.ui.viewmodel

import android.app.Application
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.network.CastleNetworkClient
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.isActive
import java.security.MessageDigest
import android.widget.Toast
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import androidx.compose.runtime.snapshotFlow

class MovieViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    val repository = MovieRepository(
        database.movieDao(),
        prefs
    )

    val settingsViewModel = SettingsViewModel(application)
    val downloadsViewModel = DownloadsViewModel(application)
    val playerViewModel = PlayerViewModel(application)
    val homeViewModel = HomeViewModel(application)

    // Settings / Sandbox / Lockout Delegations
    var isDeveloper: Boolean
        get() = settingsViewModel.isDeveloper
        private set(value) { settingsViewModel.isDeveloper = value }

    val isEmulatorDetected: Boolean get() = settingsViewModel.isEmulatorDetected
    val isLocked: Boolean get() = settingsViewModel.isLocked

    var passwordAttempts: Int
        get() = settingsViewModel.passwordAttempts
        set(value) { settingsViewModel.passwordAttempts = value }

    var showPasswordDialog: Boolean
        get() = settingsViewModel.showPasswordDialog
        set(value) { settingsViewModel.showPasswordDialog = value }

    var customMcc: String
        get() = settingsViewModel.customMcc
        set(value) { settingsViewModel.customMcc = value }

    var customCountryIso: String
        get() = settingsViewModel.customCountryIso
        set(value) { settingsViewModel.customCountryIso = value }

    var mockHost: String
        get() = settingsViewModel.mockHost
        set(value) { settingsViewModel.mockHost = value }

    var defaultStreamQuality: String
        get() = playerViewModel.defaultStreamQuality
        set(value) { playerViewModel.defaultStreamQuality = value }

    var defaultDownloadQuality: String
        get() = downloadsViewModel.defaultDownloadQuality
        set(value) { downloadsViewModel.defaultDownloadQuality = value }

    val maxParallelDownloads: Int get() = downloadsViewModel.maxParallelDownloads
    val maxConcurrentConnections: Int get() = downloadsViewModel.maxConcurrentConnections
    val notificationsUpdateEnabled: Boolean get() = settingsViewModel.notificationsUpdateEnabled
    val notificationsRecommendationsEnabled: Boolean get() = settingsViewModel.notificationsRecommendationsEnabled

    var detectedDeviceIso: String
        get() = settingsViewModel.detectedDeviceIso
        private set(value) { settingsViewModel.detectedDeviceIso = value }

    fun setUpdateNotificationsEnabled(enabled: Boolean) = settingsViewModel.setUpdateNotificationsEnabled(enabled)
    fun setRecommendationNotificationsEnabled(enabled: Boolean) = settingsViewModel.setRecommendationNotificationsEnabled(enabled)
    fun setParallelDownloads(value: Int) = downloadsViewModel.setParallelDownloads(value)
    fun setConcurrentConnections(value: Int) = downloadsViewModel.setConcurrentConnections(value)

    // 12-Hour Premium Provider Unlock Delegations
    val remoteAdsEnabled: Boolean get() = settingsViewModel.remoteAdsEnabled
    val isPremiumUnlocked: Boolean get() = settingsViewModel.isPremiumUnlocked

    var lastSupportAdClickTime: Long
        get() = settingsViewModel.lastSupportAdClickTime
        set(value) { settingsViewModel.lastSupportAdClickTime = value }

    var showSupportDialog: Boolean
        get() = settingsViewModel.showSupportDialog
        set(value) { settingsViewModel.showSupportDialog = value }

    var pendingProviderSwitch: String?
        get() = settingsViewModel.pendingProviderSwitch
        set(value) { settingsViewModel.pendingProviderSwitch = value }

    fun refreshPremiumUnlockStatus(): Boolean = settingsViewModel.refreshPremiumUnlockStatus()
    private fun fetchRemoteAdConfig() = settingsViewModel.fetchRemoteAdConfig()
    fun getRemainingUnlockTimeFormatted(): String = settingsViewModel.getRemainingUnlockTimeFormatted()
    fun launchSupportAd(context: android.content.Context) = settingsViewModel.launchSupportAd(context)
    fun verifySupportAd(requiredSeconds: Int = 13): Pair<Boolean, Long> = settingsViewModel.verifySupportAd(requiredSeconds)

    fun setDefaultStreamQualityPref(quality: String) = playerViewModel.setDefaultStreamQualityPref(quality)
    fun setDefaultDownloadQualityPref(quality: String) = downloadsViewModel.setDefaultDownloadQualityPref(quality)
    fun selectStreamByPreference(streamList: List<StreamItem>, preference: String): StreamItem? =
        playerViewModel.selectStreamByPreference(streamList, preference)
    fun selectHighestQualityStream(streamList: List<StreamItem>): StreamItem? =
        playerViewModel.selectHighestQualityStream(streamList)
    fun filterDownloadableStreams(streamList: List<StreamItem>): List<StreamItem> =
        downloadsViewModel.filterDownloadableStreams(streamList)

    // UI Dashboard / Detail Selection State
    var selectedCategoryTab: Int
        get() = homeViewModel.selectedCategoryTab
        set(value) { homeViewModel.selectedCategoryTab = value }

    var selectedSubject by mutableStateOf<MovieSubject?>(null)
    var originalSubjectDetail by mutableStateOf<MovieSubject?>(null)
    var maxSeasonLimitConstraint by mutableStateOf<Int?>(null)
    var selectedResource by mutableStateOf<com.example.data.model.ResourceDetector?>(null)
    var seasonsList by mutableStateOf<List<Int>>(emptyList())
    var selectedSeason by mutableStateOf(1)
    var episodesList by mutableStateOf<List<Episode>>(emptyList())
    var isLoadingEpisodes by mutableStateOf(false)
    var detailRecommendations by mutableStateOf<List<MovieSubject>>(emptyList())

    // Download Quality Picker State Delegations
    var downloadQualitiesList: List<StreamItem>
        get() = downloadsViewModel.downloadQualitiesList
        set(value) { downloadsViewModel.downloadQualitiesList = value }
    var isFetchingDownloadQualities: Boolean
        get() = downloadsViewModel.isFetchingDownloadQualities
        set(value) { downloadsViewModel.isFetchingDownloadQualities = value }
    var downloadQualityError: String?
        get() = downloadsViewModel.downloadQualityError
        set(value) { downloadsViewModel.downloadQualityError = value }

    // Player / Streaming Resolver Delegations
    var currentEpisode: Episode?
        get() = playerViewModel.currentEpisode
        set(value) { playerViewModel.currentEpisode = value }

    var playInfo: PlayInfo?
        get() = playerViewModel.playInfo
        set(value) { playerViewModel.playInfo = value }

    var selectedStream: StreamItem?
        get() = playerViewModel.selectedStream
        set(value) { playerViewModel.selectedStream = value }

    var selectedSubtitle: SubtitleItem?
        get() = playerViewModel.selectedSubtitle
        set(value) { playerViewModel.selectedSubtitle = value }

    var isPlaying: Boolean
        get() = playerViewModel.isPlaying
        set(value) { playerViewModel.isPlaying = value }

    var playbackProgressMs: Long
        get() = playerViewModel.playbackProgressMs
        set(value) { playerViewModel.playbackProgressMs = value }

    var isPlaybackLoading: Boolean
        get() = playerViewModel.isPlaybackLoading
        set(value) { playerViewModel.isPlaybackLoading = value }

    var mediaDurationMs: Long
        get() = playerViewModel.mediaDurationMs
        set(value) { playerViewModel.mediaDurationMs = value }

    var isLiveTvPlaying: Boolean
        get() = playerViewModel.isLiveTvPlaying
        set(value) { playerViewModel.isLiveTvPlaying = value }

    // Home / Feed Delegations
    val trendingMovies: StateFlow<List<MovieSubject>> get() = homeViewModel.trendingMovies
    val categoryMovies: StateFlow<List<MovieSubject>> get() = homeViewModel.categoryMovies
    val categorySections: StateFlow<List<CategorySection>> get() = homeViewModel.categorySections

    private val currentProviderKey: String
        get() = activeProvider
    private val providerSelectedTab = mutableMapOf<String, Int>(
        PreferencesManager.PROVIDER_CASTLE to 0
    )

    val searchResults: StateFlow<List<MovieSubject>> get() = homeViewModel.searchResults
    var isSearching: Boolean
        get() = homeViewModel.isSearching
        set(value) { homeViewModel.isSearching = value }
    var isDashboardLoading: Boolean
        get() = homeViewModel.isDashboardLoading
        set(value) { homeViewModel.isDashboardLoading = value }
    var isCategoryLoading: Boolean
        get() = homeViewModel.isCategoryLoading
        set(value) { homeViewModel.isCategoryLoading = value }
    var searchQuery: String
        get() = homeViewModel.searchQuery
        set(value) { homeViewModel.searchQuery = value }
    val searchSuggestions: StateFlow<List<String>> get() = homeViewModel.searchSuggestions
    private val _cloudFavoritesCastle = MutableStateFlow<List<FavoriteEntity>>(emptyList())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val favoritesList: StateFlow<List<FavoriteEntity>> = combine(
        combine(snapshotFlow { isLoggedIn }, snapshotFlow { activeProvider }) { loggedIn, provider -> loggedIn to provider },
        _cloudFavoritesCastle,
        repository.favorites
    ) { (loggedIn, _), cloudCastle, localFavs ->
        if (loggedIn) cloudCastle
        else localFavs.filter { it.id.startsWith("castle_") }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val historyList: StateFlow<List<HistoryEntity>> = combine(
        repository.history,
        snapshotFlow { activeProvider }
    ) { list, _ ->
        list.filter { it.id.startsWith("castle_") || it.subjectId.startsWith("castle_") }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // Real User Authentication State
    var isLoggedIn by mutableStateOf(false)
        private set
    var currentUserProfile by mutableStateOf<com.example.data.model.UserProfile?>(null)
        private set
    var authErrorMsg by mutableStateOf("")
    var isAuthLoading by mutableStateOf(false)

    // Active Provider
    var activeProvider by mutableStateOf(prefs.activeProvider)
        private set

    val isCastle: Boolean
        get() = activeProvider == PreferencesManager.PROVIDER_CASTLE

    val defaultCategories: List<Pair<Int, String>> get() = homeViewModel.defaultCategories
    val activeCategories: StateFlow<List<Pair<Int, String>>> get() = homeViewModel.activeCategories

    // Download Cache Delegations
    var downloadedFiles: List<java.io.File>
        get() = downloadsViewModel.downloadedFiles
        set(value) { downloadsViewModel.downloadedFiles = value }
    var activeDownloads: List<ActiveDownload>
        get() = downloadsViewModel.activeDownloads
        set(value) { downloadsViewModel.activeDownloads = value }
    var inAppDownloads: List<ActiveDownload>
        get() = downloadsViewModel.inAppDownloads
        set(value) { downloadsViewModel.inAppDownloads = value }
    var isDownloadScanLoaded: Boolean
        get() = downloadsViewModel.isDownloadScanLoaded
        set(value) { downloadsViewModel.isDownloadScanLoaded = value }
    var playingDownloadedFile: java.io.File?
        get() = downloadsViewModel.playingDownloadedFile
        set(value) { downloadsViewModel.playingDownloadedFile = value }

    // App In-App Update Delegations
    var availableUpdateInfo: AppUpdateInfo?
        get() = settingsViewModel.availableUpdateInfo
        set(value) { settingsViewModel.availableUpdateInfo = value }
    val isCheckingUpdate: Boolean get() = settingsViewModel.isCheckingUpdate
    val isDownloadingUpdate: Boolean get() = settingsViewModel.isDownloadingUpdate
    val updateDownloadProgress: Int get() = settingsViewModel.updateDownloadProgress
    val updateStatusMessage: String get() = settingsViewModel.updateStatusMessage
    init {
        // Auto-migrate legacy blocked regions (CA, UK) to Australia (English/Hollywood)
        if (prefs.localIso.lowercase() in listOf("ca", "uk", "gb")) {
            prefs.localIso = "au"
            prefs.spCode = "50501"
            prefs.localCountry = "Australia"
            prefs.countryCode = "61"
            customCountryIso = "au"
            customMcc = "50501"
        }
        if (prefs.mockHost.contains("10.0.2.2") || prefs.mockHost.contains("run.app") || prefs.mockHost.contains("ais-dev-") || prefs.mockHost.isEmpty()) {
            prefs.mockHost = "http://127.0.0.1:3000"
            mockHost = "http://127.0.0.1:3000"
        }
        loadActiveCategories()
        checkLockoutStatus()
        autoDetectAndApplyLocation()
        loadDashboardContent()
        checkUserSession()
        loadSearchSuggestions()
        refreshWatchlist()
        scanDownloadedFiles()
        checkForUpdates(isManualCheck = false)
        fetchRemoteAdConfig()
        scheduleBackgroundNotifications()
    }

    private fun scheduleBackgroundNotifications() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val history = repository.getAllHistoryDirect()
                com.example.worker.RecommendationAndUpdateWorker.schedule(getApplication(), history)
            } catch (_: Exception) {
                com.example.worker.RecommendationAndUpdateWorker.schedule(getApplication())
            }
        }
    }

    fun handleNotificationIntent(intent: android.content.Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_UPDATE, false)) {
            intent.removeExtra(com.example.util.AppNotificationHelper.EXTRA_OPEN_UPDATE)
            checkForUpdates(isManualCheck = true)
            return
        }
        val subjectId = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_ID) ?: return
        val name = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_NAME) ?: return
        val poster = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_POSTER) ?: ""
        val isTv = intent.getBooleanExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_IS_TV, false)
        val provider = intent.getStringExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_PROVIDER)
        intent.removeExtra(com.example.util.AppNotificationHelper.EXTRA_SUBJECT_ID)

        if (!provider.isNullOrBlank() && provider != prefs.activeProvider) {
            switchProvider(provider)
        }
        selectSubject(
            MovieSubject(
                id = subjectId,
                name = name,
                poster = poster,
                isTvShow = isTv
            )
        )
    }

    fun checkForUpdates(isManualCheck: Boolean = false, onComplete: ((Boolean, String) -> Unit)? = null) =
        settingsViewModel.checkForUpdates(isManualCheck, onComplete)

    fun downloadAndInstallUpdate(context: android.content.Context, downloadUrl: String) =
        settingsViewModel.downloadAndInstallUpdate(context, downloadUrl)

    fun scanDownloadedFiles() = downloadsViewModel.scanDownloadedFiles()
    fun switchProvider(provider: String) {
        if (activeProvider == provider) return
        val oldProvider = activeProvider
        providerSelectedTab[oldProvider] = selectedCategoryTab
        prefs.activeProvider = provider
        activeProvider = provider

        selectedSubject = null
        originalSubjectDetail = null
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = false
        currentEpisode = null
        playInfo = null
        isPlaying = false
        isPlaybackLoading = false

        repository.clearCaches()
        homeViewModel.clearAllFeeds()

        loadActiveCategories()
        val defaultTab = 0
        val targetTab = providerSelectedTab[provider] ?: defaultTab
        selectedCategoryTab = if (activeCategories.value.any { it.first == targetTab }) targetTab else (activeCategories.value.firstOrNull()?.first ?: defaultTab)

        loadDashboardContent()
        loadSearchSuggestions()
        checkUserSession()
        refreshWatchlist()
    }
    fun loadActiveCategories() = homeViewModel.loadActiveCategories(activeProvider)
    fun addCategory(id: Int, name: String) = homeViewModel.addCategory(id, name)
    fun prefetchCategory(categoryId: Int) = homeViewModel.prefetchCategory(categoryId)
    fun removeCategory(id: Int) = homeViewModel.removeCategory(id)
    fun loadSearchSuggestions(query: String? = null) = homeViewModel.loadSearchSuggestions(query)
    fun checkUserSession() {
        viewModelScope.launch {
            try {
                val token = prefs.castleAuthToken
                val info = prefs.castleUserInfoJson
                if (!token.isNullOrEmpty() && !info.isNullOrEmpty()) {
                    try {
                        currentUserProfile = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).fromJson(info)
                        isLoggedIn = true
                        refreshWatchlist()
                    } catch (_: Exception) {
                        isLoggedIn = false
                        currentUserProfile = null
                    }
                } else {
                    isLoggedIn = false
                    currentUserProfile = null
                }
            } catch (_: Exception) {
                // Ignore session check failure
            }
        }
    }

    fun requestOtp(email: String, isRegister: Boolean, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                val ok = CastleNetworkClient.sendEmailLoginCode(email)
                if (ok) {
                    onSuccess()
                } else {
                    authErrorMsg = "Failed to send verification code. Please check your email."
                    onError(authErrorMsg)
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun loginWithPassword(email: String, password: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                val result = CastleNetworkClient.loginWithEmailCode(email, password)
                if (result != null && !result.token.isNullOrEmpty()) {
                    prefs.castleAuthToken = result.token
                    prefs.castleUserId = result.uid
                    val profile = com.example.data.model.UserProfile(
                        username = result.nickname.ifBlank { result.email.ifBlank { email } },
                        nickname = result.nickname.ifBlank { "ZnihubUser" },
                        avatar = "",
                        email = result.email.ifBlank { email },
                        userId = result.uid
                    )
                    prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    isLoggedIn = true
                    authErrorMsg = ""
                    syncLocalCastleFavoritesToCloud(result.token, result.uid)
                    loadDashboardContent()
                    onSuccess()
                } else {
                    authErrorMsg = "Login failed. Please verify your OTP code."
                    onError(authErrorMsg)
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun registerAccount(
        email: String,
        password: String,
        otp: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit,
        displayName: String = ""
    ) {
        viewModelScope.launch {
            isAuthLoading = true
            authErrorMsg = ""
            try {
                val codeToUse = if (otp.isNotBlank()) otp else password
                val result = CastleNetworkClient.loginWithEmailCode(email, codeToUse)
                if (result != null && !result.token.isNullOrEmpty()) {
                    prefs.castleAuthToken = result.token
                    prefs.castleUserId = result.uid
                    val nick = if (displayName.isNotBlank()) displayName else result.nickname.ifBlank { "ZnihubUser" }
                    if (displayName.isNotBlank()) {
                        try {
                            CastleNetworkClient.updateProfile(displayName, null, result.token, result.uid)
                        } catch (_: Exception) {}
                    }
                    val profile = com.example.data.model.UserProfile(
                        username = nick,
                        nickname = nick,
                        avatar = "",
                        email = result.email.ifBlank { email },
                        userId = result.uid
                    )
                    prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(profile)
                    currentUserProfile = profile
                    isLoggedIn = true
                    authErrorMsg = ""
                    syncLocalCastleFavoritesToCloud(result.token, result.uid)
                    loadDashboardContent()
                    onSuccess()
                } else {
                    authErrorMsg = "Sign up / login failed. Please verify your OTP code."
                    onError(authErrorMsg)
                }
            } catch (e: Exception) {
                authErrorMsg = parseErrorMessage(e)
                onError(authErrorMsg)
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun updateProfile(nickname: String, avatar: String, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                val token = prefs.castleAuthToken ?: ""
                val uid = prefs.castleUserId ?: ""
                val ok = CastleNetworkClient.updateProfile(nickname, avatar.takeIf { it.isNotBlank() }, token, uid)
                if (ok) {
                    val curr = currentUserProfile
                    val updated = com.example.data.model.UserProfile(
                        userId = curr?.userId ?: uid,
                        username = nickname,
                        nickname = nickname,
                        email = curr?.email ?: "",
                        avatar = if (avatar.isNotBlank()) avatar else (curr?.avatar ?: "")
                    )
                    prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(updated)
                    currentUserProfile = updated
                    onSuccess()
                } else {
                    onError("Failed to update profile")
                }
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun uploadAvatarAndModifyProfile(nickname: String, imageBytes: ByteArray, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            isAuthLoading = true
            try {
                val token = prefs.castleAuthToken ?: ""
                val uid = prefs.castleUserId ?: ""
                val avatarUrl = CastleNetworkClient.uploadAvatar(imageBytes, token)
                val nickToUse = if (nickname.isNotBlank()) nickname else (currentUserProfile?.nickname ?: "ZnihubUser")
                CastleNetworkClient.updateProfile(nickToUse, avatarUrl, token, uid)
                try {
                    val app = getApplication<Application>()
                    val localAvatarFile = java.io.File(app.filesDir, "castle_avatar.jpg")
                    localAvatarFile.outputStream().use { out ->
                        out.write(imageBytes)
                    }
                } catch (_: Exception) {}
                val updated = com.example.data.model.UserProfile(
                    userId = currentUserProfile?.userId ?: uid,
                    username = nickToUse,
                    nickname = nickToUse,
                    email = currentUserProfile?.email ?: "",
                    avatar = avatarUrl ?: currentUserProfile?.avatar ?: ""
                )
                prefs.castleUserInfoJson = com.squareup.moshi.Moshi.Builder().build().adapter(com.example.data.model.UserProfile::class.java).toJson(updated)
                currentUserProfile = updated
                onSuccess()
            } catch (e: Exception) {
                onError(parseErrorMessage(e))
            } finally {
                isAuthLoading = false
            }
        }
    }

    fun logoutUser(onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                if (isCastle) {
                    prefs.castleAuthToken = null
                    prefs.castleUserId = null
                    prefs.castleUserInfoJson = null
                    _cloudFavoritesCastle.value = emptyList()
                }
            } catch (_: Exception) {
                // Ignore
            } finally {
                isLoggedIn = false
                currentUserProfile = null
                prefs.sessionIdCookie = ""
                loadDashboardContent()
                onSuccess()
            }
        }
    }

    private fun checkLockoutStatus() = settingsViewModel.checkLockoutStatus()

    fun submitDeveloperPassword(password: String): Boolean {
        val ok = settingsViewModel.submitDeveloperPassword(password)
        if (ok) loadDashboardContent()
        return ok
    }
    fun applyCustomSandbox(mcc: String, iso: String, isManual: Boolean = true) {
        if (isManual) {
            prefs.hasUserManuallySetLocation = true
        }
        prefs.spCode = mcc
        prefs.localIso = iso
        val (country, code) = when (iso.lowercase()) {
            "in" -> "India" to "91"
            "us" -> "United States" to "1"
            "au" -> "Australia" to "61"
            "de" -> "Germany" to "49"
            "nl" -> "Netherlands" to "31"
            "fr" -> "France" to "33"
            "it" -> "Italy" to "39"
            "mx" -> "Mexico" to "52"
            "id" -> "Indonesia" to "62"
            "ph" -> "Philippines" to "63"
            "my" -> "Malaysia" to "60"
            "br" -> "Brazil" to "55"
            "ru" -> "Russia" to "7"
            "ke" -> "Kenya" to "254"
            "ng" -> "Nigeria" to "234"
            "ci" -> "Cote D'Ivoire" to "225"
            "dz" -> "Algeria" to "213"
            "pk" -> "Pakistan" to "92"
            "bd" -> "Bangladesh" to "880"
            else -> "India" to "91"
        }
        prefs.localCountry = country
        prefs.countryCode = code
        customMcc = mcc
        customCountryIso = iso

        val currentTab = selectedCategoryTab
        val cachedCat = repository.getCachedCategoryList(currentTab)
        val cachedSec = repository.getCachedCategorySections(currentTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedCat.isNotEmpty() || cachedSec.isNotEmpty() || cachedTrending.isNotEmpty()) {
            homeViewModel.applyFeedSnapshot(cachedTrending, cachedCat, cachedSec)
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            homeViewModel.applyFeedSnapshot(emptyList(), emptyList(), emptyList())
        }
        // Fetch fresh content across all tabs in background
        viewModelScope.launch(Dispatchers.Main) {
            refreshAllTabs(forceNetwork = true)
        }
    }

    fun autoDetectAndApplyLocation() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val detectedIso = com.example.util.GeoLocationDetector.detectCountryIso(getApplication())
                val isoUpper = detectedIso.uppercase()
                withContext(Dispatchers.Main) {
                    detectedDeviceIso = isoUpper
                }
                if (prefs.hasUserManuallySetLocation) return@launch

                // Check supported regions
                val (mcc, country, code) = when (isoUpper) {
                    "AU" -> Triple("50501", "Australia", "61")
                    "DE" -> Triple("26201", "Germany", "49")
                    "MX" -> Triple("334020", "Mexico", "52")
                    "CI" -> Triple("61203", "Cote D'Ivoire", "225")
                    "MY" -> Triple("50212", "Malaysia", "60")
                    "PH" -> Triple("51503", "Philippines", "63")
                    "NL" -> Triple("20404", "Netherlands", "31")
                    "PK" -> Triple("41001", "Pakistan", "92")
                    "BD" -> Triple("47001", "Bangladesh", "880")
                    "DZ" -> Triple("60301", "Algeria", "213")
                    "KE" -> Triple("63902", "Kenya", "254")
                    "ID" -> Triple("51010", "Indonesia", "62")
                    "BR" -> Triple("72405", "Brazil", "55")
                    "RU" -> Triple("25001", "Russia", "7")
                    "NG" -> Triple("62120", "Nigeria", "234")
                    "FR" -> Triple("20801", "France", "33")
                    "IT" -> Triple("22201", "Italy", "39")
                    "IN" -> Triple("40401", "India", "91")
                    else -> Triple("40401", "India", "91") // Default fallback to India if not in list
                }

                val finalIso = if (mcc == "40401" && isoUpper != "IN") "in" else isoUpper.lowercase()

                // Configure Live TV default based on user location (IN -> IN_GEO India Geo-Locked)
                try {
                    val liveTvPrefs = getApplication<Application>().getSharedPreferences("livetv_prefs", android.content.Context.MODE_PRIVATE)
                    if (!liveTvPrefs.getBoolean("livetv_user_manually_set", false)) {
                        val (tvCode, tvName, tvFlag) = if (isoUpper == "IN" || finalIso == "in") {
                            Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
                        } else {
                            getLiveTvInfoForIso(isoUpper)
                        }
                        liveTvPrefs.edit()
                            .putString("selected_country_code", tvCode)
                            .putString("selected_country_name", tvName)
                            .putString("selected_country_flag", tvFlag)
                            .apply()
                    }
                } catch (_: Exception) {}

                // If location is different than currently saved, apply it
                if (prefs.localIso != finalIso) {
                    withContext(Dispatchers.Main) {
                        applyCustomSandbox(mcc, finalIso, isManual = false)
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun getLiveTvInfoForIso(iso: String): Triple<String, String, String> {
        return when (iso.uppercase()) {
            "IN" -> Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
            "AU" -> Triple("AU", "Australia", "🇦🇺")
            "DE" -> Triple("DE", "Germany", "🇩🇪")
            "MX" -> Triple("MX", "Mexico", "🇲🇽")
            "MY" -> Triple("MY", "Malaysia", "🇲🇾")
            "PH" -> Triple("PH", "Philippines", "🇵🇭")
            "NL" -> Triple("NL", "Netherlands", "🇳🇱")
            "PK" -> Triple("PK", "Pakistan", "🇵🇰")
            "BD" -> Triple("BD", "Bangladesh", "🇧🇩")
            "DZ" -> Triple("DZ", "Algeria", "🇩🇿")
            "KE" -> Triple("KE", "Kenya", "🇰🇪")
            "CI" -> Triple("CI", "Cote D'Ivoire", "🇨🇮")
            "ID" -> Triple("ID", "Indonesia", "🇮🇩")
            "BR" -> Triple("BR", "Brazil", "🇧🇷")
            "RU" -> Triple("RU", "Russia", "🇷🇺")
            "NG" -> Triple("NG", "Nigeria", "🇳🇬")
            "FR" -> Triple("FR", "France", "🇫🇷")
            "IT" -> Triple("IT", "Italy", "🇮🇹")
            else -> Triple("IN_GEO", "India Geo-Locked", "🇮🇳")
        }
    }

    fun refreshAllTabs(forceNetwork: Boolean = true) = homeViewModel.refreshAllTabs(forceNetwork)

    fun resetSandbox() {
        prefs.clearDeveloperBypass()
        isDeveloper = false
        checkLockoutStatus()
    }

    fun updateMockHost(host: String) {
        settingsViewModel.updateMockHost(host)
        loadDashboardContent(forceNetwork = true)
    }

    fun loadDashboardContent(forceNetwork: Boolean = false) = homeViewModel.loadDashboardContent(forceNetwork)
    fun loadCategoryList(categoryId: Int, forceNetwork: Boolean = false) = homeViewModel.loadCategoryList(categoryId, forceNetwork)
    suspend fun getPlaylistContentForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getPlaylistContentForSection(section)
    suspend fun getGenreTopForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getGenreTopForSection(section)
    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> = homeViewModel.getRankingListForSection(section)
    suspend fun getRankingListWithCategoriesForSection(
        section: CategorySection,
        categoryTypeOverride: String? = null
    ): Pair<List<MovieSubject>, List<com.example.data.model.RankingCategory>> =
        homeViewModel.getRankingListWithCategoriesForSection(section, categoryTypeOverride)

    val searchPage: Int get() = homeViewModel.searchPage
    val isSearchLoadingMore: Boolean get() = homeViewModel.isSearchLoadingMore
    val canSearchLoadMore: Boolean get() = homeViewModel.canSearchLoadMore

    fun searchMovies(query: String, immediate: Boolean = false) = homeViewModel.searchMovies(query, immediate)
    fun loadMoreSearchResults() = homeViewModel.loadMoreSearchResults()
    private fun setupSubjectWithDetail(detail: MovieSubject) {
        selectedSubject = detail
        originalSubjectDetail = detail
        
        val autoMatch = detail.resourceDetectors.find { detector ->
            val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(detail.name)
            val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
            extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
        } ?: detail.resourceDetectors.firstOrNull()
        selectedResource = autoMatch

        if (autoMatch != null && autoMatch.resourceId.startsWith("dub_")) {
            val dubSubjectId = autoMatch.resourceId.substringAfter("dub_")
            val dubDetail = repository.getCachedDetail(dubSubjectId)
            if (dubDetail != null) {
                selectedSubject = dubDetail
                val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(dubSubjectId, selectedSeason)
            } else {
                val rawSeasons = if (detail.isTvShow) detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                if (!seasonsList.contains(selectedSeason)) {
                    selectedSeason = seasonsList.firstOrNull() ?: 1
                }
                episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
            }
        } else {
            val rawSeasons = if (detail.isTvShow) {
                detail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted()
            } else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
            if (!seasonsList.contains(selectedSeason)) {
                selectedSeason = seasonsList.firstOrNull() ?: 1
            }
            episodesList = repository.getCachedEpisodes(detail.id, selectedSeason)
        }
    }

    fun selectSubject(subject: MovieSubject) {
        maxSeasonLimitConstraint = parseMaxSeasonFromName(subject.name)
        currentEpisode = null
        playInfo = null
        detailRecommendations = emptyList()
        episodesList = emptyList()
        seasonsList = emptyList()
        selectedSeason = 1
        isLoadingEpisodes = subject.isTvShow

        if (subject.id.startsWith("tmdb_")) {
            selectedSubject = subject
            originalSubjectDetail = subject
            viewModelScope.launch {
                try {
                    val searchResults = repository.search(subject.name)
                    val matched = searchResults.firstOrNull { 
                        it.name.equals(subject.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull {
                        it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull()

                    if (matched != null) {
                        val fullDetail = repository.getDetail(matched.id)
                        if (fullDetail != null) {
                            setupSubjectWithDetail(fullDetail)
                            selectedSubject = fullDetail
                            originalSubjectDetail = fullDetail
                            if (fullDetail.isTvShow) {
                                episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                            }
                            try {
                                detailRecommendations = repository.getDetailRec(fullDetail.id)
                            } catch (_: Exception) {}
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Error resolving TMDB subject", e)
                } finally {
                    isLoadingEpisodes = false
                }
            }
            return
        }

        // Check cache for instant load
        val cachedDetail = repository.getCachedDetail(subject.id)
        if (cachedDetail != null) {
            setupSubjectWithDetail(cachedDetail)
        } else {
            selectedSubject = subject
            originalSubjectDetail = subject
            val initialSeasons = if (subject.isTvShow) (1..subject.totalSeasons).toList() else emptyList()
            seasonsList = if (maxSeasonLimitConstraint != null) initialSeasons.filter { it <= maxSeasonLimitConstraint!! } else initialSeasons
            val autoMatch = subject.resourceDetectors.find { detector ->
                val titleMatch = Regex("\\[(.*?)\\]|\\((.*?)\\)").find(subject.name)
                val extractedLang = titleMatch?.groupValues?.find { v -> v.isNotEmpty() && v != titleMatch.value } ?: ""
                extractedLang.isNotEmpty() && detector.name.contains(extractedLang, ignoreCase = true)
            } ?: subject.resourceDetectors.firstOrNull()
            selectedResource = autoMatch
        }
        
        viewModelScope.launch {
            try {
                val recs = repository.getDetailRec(subject.id)
                detailRecommendations = recs
                // Warm up recommendation poster images immediately like Vega
                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                recs.take(10).forEach { recMovie ->
                    if (recMovie.poster.isNotEmpty()) {
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(recMovie.poster)
                            .memoryCacheKey(recMovie.poster)
                            .diskCacheKey(recMovie.poster)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }
            } catch (e: Exception) {
                // Ignore failure for recommendations
            }
            try {
                val fullDetail = repository.getDetail(subject.id)
                if (fullDetail != null) {
                    setupSubjectWithDetail(fullDetail)
                    if (isCastle) {
                        detailRecommendations = repository.getDetailRec(subject.id)
                    }
                    
                    val currentAutoMatch = selectedResource
                    if (currentAutoMatch != null && currentAutoMatch.resourceId.startsWith("dub_")) {
                        val dubSubjectId = currentAutoMatch.resourceId.substringAfter("dub_")
                        val dubDetail = repository.getDetail(dubSubjectId)
                        if (dubDetail != null) {
                            selectedSubject = dubDetail
                            val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                            seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                            if (!seasonsList.contains(selectedSeason)) {
                                selectedSeason = seasonsList.firstOrNull() ?: 1
                            }
                            episodesList = repository.getEpisodes(dubSubjectId, selectedSeason)
                        }
                    } else if (fullDetail.isTvShow) {
                        episodesList = repository.getEpisodes(fullDetail.id, selectedSeason)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch full subject detail", e)
            } finally {
                isLoadingEpisodes = false
            }
        }
    }

    fun loadEpisodesForSeason(season: Int) {
        selectedSeason = season
        val activeSubjectId = if (selectedResource?.resourceId?.startsWith("dub_") == true) {
            selectedResource!!.resourceId.substringAfter("dub_")
        } else {
            originalSubjectDetail?.id ?: selectedSubject?.id ?: return
        }
        isLoadingEpisodes = true
        viewModelScope.launch {
            try {
                episodesList = repository.getEpisodes(activeSubjectId, season)
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to load episodes for season $season", e)
            } finally {
                isLoadingEpisodes = false
            }
        }
    }

    fun selectEpisode(episode: Episode) {
        val subject = selectedSubject ?: return
        isPlaying = false
        isPlaybackLoading = true
        currentEpisode = episode
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
        // Immediately reset playbackProgressMs so player never bleeds old episode position into new episode
        playbackProgressMs = 0L
        mediaDurationMs = 0L

        viewModelScope.launch {
            try {
                // Fetch saved watch history for THIS specific episode BEFORE setting currentEpisode
                val cleanSubjectId = subject.id.removePrefix("castle_")
                val prefix = "castle"
                val historyId = "${prefix}_${cleanSubjectId}_S${episode.seasonNumber}_E${episode.episodeNumber}"
                val existingProgress = repository.getHistoryById(historyId)
                    ?: repository.getHistoryById("${subject.id}_S${episode.seasonNumber}_E${episode.episodeNumber}")
                
                val resumePos = if (existingProgress != null) {
                    if (existingProgress.totalTime > 0 && existingProgress.seeTime >= existingProgress.totalTime * 0.95f) {
                        0L
                    } else {
                        existingProgress.seeTime
                    }
                } else 0L

                currentEpisode = episode
                playbackProgressMs = resumePos
                mediaDurationMs = existingProgress?.totalTime ?: 0L

                val resolvedPlayInfo = repository.getPlayInfo(
                    subject.id,
                    episode.seasonNumber,
                    episode.episodeNumber,
                    resourceId = selectedResource?.resourceId
                )

                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch episode play info", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    fun getDownloadStorageDir(context: android.content.Context): java.io.File =
        downloadsViewModel.getDownloadStorageDir(context)

    fun getEpisodeStorageDir(context: android.content.Context, safeShowName: String, safeEpisodeName: String): java.io.File =
        downloadsViewModel.getEpisodeStorageDir(context, safeShowName, safeEpisodeName)

    fun downloadShowPosterOnce(safeShowName: String, posterUrl: String, showDir: java.io.File) =
        downloadsViewModel.downloadShowPosterOnce(safeShowName, posterUrl, showDir)

    fun downloadAllSubtitles(
        targetEpDir: java.io.File,
        safeTitle: String,
        subtitles: List<SubtitleItem>
    ) = downloadsViewModel.downloadAllSubtitles(targetEpDir, safeTitle, subtitles)

    fun fetchMovieDownloadQualities(subject: MovieSubject) =
        downloadsViewModel.fetchMovieDownloadQualities(
            subject = subject,
            selectedSubject = selectedSubject,
            currentPlayInfo = playInfo,
            selectedResource = selectedResource,
            defaultStreamQuality = defaultStreamQuality
        )

    fun downloadMovieDirect(
        context: android.content.Context,
        subject: MovieSubject,
        targetQuality: String? = null
    ) = downloadsViewModel.downloadMovieDirect(
        context = context,
        subject = subject,
        selectedSubject = selectedSubject,
        currentPlayInfo = playInfo,
        selectedResource = selectedResource,
        selectedStream = selectedStream,
        defaultStreamQuality = defaultStreamQuality,
        targetQuality = targetQuality
    )

    fun downloadSingleEpisode(
        context: android.content.Context,
        subject: MovieSubject,
        episode: Episode
    ) = downloadsViewModel.downloadSingleEpisode(
        context = context,
        subject = subject,
        episode = episode,
        selectedResource = selectedResource,
        currentPlayInfo = playInfo,
        currentEpisode = currentEpisode,
        defaultStreamQuality = defaultStreamQuality
    )

    fun startDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        streamUrl: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        targetQuality: String? = null
    ) = downloadsViewModel.startDownload(
        context = context,
        subject = subject,
        safeTitle = safeTitle,
        streamUrl = streamUrl,
        cookies = cookies,
        subtitles = subtitles,
        targetQuality = targetQuality
    )

    fun startHlsDownload(
        context: android.content.Context,
        subject: MovieSubject,
        safeTitle: String,
        m3u8Url: String,
        cookies: String = "",
        subtitles: List<SubtitleItem> = emptyList(),
        targetQuality: String? = null
    ) = downloadsViewModel.startHlsDownload(
        context = context,
        subject = subject,
        safeTitle = safeTitle,
        m3u8Url = m3u8Url,
        cookies = cookies,
        subtitles = subtitles,
        targetQuality = targetQuality
    )

    fun cancelInAppDownload(id: Long) = downloadsViewModel.cancelInAppDownload(id)
    fun cancelAnyDownload(context: android.content.Context, active: ActiveDownload) = downloadsViewModel.cancelAnyDownload(context, active)
    fun isInAppDownload(id: Long): Boolean = downloadsViewModel.isInAppDownload(id)
    fun isDownloadCancelled(id: Long): Boolean = downloadsViewModel.isDownloadCancelled(id)
    fun pauseInAppDownload(id: Long) = downloadsViewModel.pauseInAppDownload(id)
    fun resumeInAppDownload(id: Long) = downloadsViewModel.resumeInAppDownload(id)
    fun markDownloadReplaced(oldId: Long) = downloadsViewModel.markDownloadReplaced(oldId)

    fun downloadEpisodesBatch(
        context: android.content.Context,
        episodes: List<Episode>,
        targetQuality: String? = null,
        onProgressUpdate: ((Int, Int) -> Unit)? = null
    ) {
        val subject = selectedSubject ?: return
        downloadsViewModel.downloadEpisodesBatch(
            context = context,
            subject = subject,
            episodes = episodes,
            selectedResource = selectedResource,
            currentPlayInfo = playInfo,
            currentEpisode = currentEpisode,
            targetQuality = targetQuality,
            onProgressUpdate = onProgressUpdate
        )
    }
    fun selectMovieDirect() {
        val subject = selectedSubject ?: return
        if (subject.id.startsWith("tmdb_")) {
            isPlaybackLoading = true
            selectedStream = null
            if (playInfo == null) {
                playInfo = PlayInfo()
            }
            viewModelScope.launch {
                try {
                    val searchResults = repository.search(subject.name)
                    val matched = searchResults.firstOrNull { 
                        it.name.equals(subject.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull {
                        it.name.contains(subject.name, ignoreCase = true) || subject.name.contains(it.name, ignoreCase = true)
                    } ?: searchResults.firstOrNull()

                    if (matched != null) {
                        val fullDetail = repository.getDetail(matched.id)
                        if (fullDetail != null) {
                            setupSubjectWithDetail(fullDetail)
                            selectedSubject = fullDetail
                            selectMovieDirect()
                            return@launch
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("MovieViewModel", "Failed to resolve tmdb for direct play", e)
                } finally {
                    isPlaybackLoading = false
                }
            }
            return
        }
        isPlaybackLoading = true
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
        viewModelScope.launch {
            try {
                val resolvedPlayInfo = repository.getPlayInfo(
                    subject.id,
                    0,
                    0,
                    resourceId = selectedResource?.resourceId
                )
                // Fetch history before setting playInfo to prevent race condition with ExoPlayer
                val cleanSubjectId = subject.id.removePrefix("castle_")
                val prefix = "castle"
                val existingProgress = repository.getHistoryById("${prefix}_$cleanSubjectId")
                    ?: repository.getHistoryById(subject.id)
                if (existingProgress != null) {
                    playbackProgressMs = existingProgress.seeTime
                    mediaDurationMs = existingProgress.totalTime
                } else {
                    playbackProgressMs = 0L
                    mediaDurationMs = 0L
                }

                selectedStream = selectStreamByPreference(resolvedPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (resolvedPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: resolvedPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
                playInfo = resolvedPlayInfo
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to fetch movie play info", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    fun selectLanguageResource(resource: com.example.data.model.ResourceDetector) {
        selectedResource = resource
        val originalSubject = originalSubjectDetail ?: selectedSubject ?: return
        isPlaybackLoading = true
        selectedStream = null
        if (playInfo == null) {
            playInfo = PlayInfo()
        }
        viewModelScope.launch {
            try {
                if (resource.resourceId.startsWith("dub_")) {
                    val dubSubjectId = resource.resourceId.substringAfter("dub_")
                    val dubDetail = repository.getDetail(dubSubjectId)
                    if (dubDetail != null) {
                        selectedSubject = dubDetail
                        val rawSeasons = if (dubDetail.isTvShow) dubDetail.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                        seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                        if (!seasonsList.contains(selectedSeason)) {
                            selectedSeason = seasonsList.firstOrNull() ?: 1
                        }
                        episodesList = repository.getEpisodes(dubSubjectId, selectedSeason)
                    }
                } else {
                    selectedSubject = originalSubject
                    val rawSeasons = if (originalSubject.isTvShow) originalSubject.seasonList.filter { it.episodeList.isNotEmpty() }.map { it.season }.sorted() else emptyList()
                    seasonsList = if (maxSeasonLimitConstraint != null) rawSeasons.filter { it <= maxSeasonLimitConstraint!! } else rawSeasons
                    if (!seasonsList.contains(selectedSeason)) {
                        selectedSeason = seasonsList.firstOrNull() ?: 1
                    }
                    episodesList = repository.getEpisodes(originalSubject.id, selectedSeason)
                }

                val activeSubjectId = selectedSubject?.id ?: originalSubject.id
                val epNum = currentEpisode?.episodeNumber ?: 1
                val seNum = currentEpisode?.seasonNumber ?: 1

                val previousSubs = playInfo?.subTitleList ?: emptyList()
                val resolvedPlayInfo = if (originalSubject.isTvShow) {
                    repository.getPlayInfo(activeSubjectId, seNum, epNum, resourceId = resource.resourceId)
                } else {
                    repository.getPlayInfo(activeSubjectId, 0, 0, resourceId = resource.resourceId)
                }
                val mergedSubs = (resolvedPlayInfo.subTitleList + previousSubs)
                    .filter { it.url.isNotBlank() }
                    .distinctBy { it.url.trim().lowercase() }
                val finalPlayInfo = resolvedPlayInfo.copy(subTitleList = mergedSubs)
                playInfo = finalPlayInfo
                selectedStream = selectStreamByPreference(finalPlayInfo.streamList, defaultStreamQuality)
                val isDubSelected = selectedResource?.name?.contains("dub", ignoreCase = true) == true
                selectedSubtitle = if (isDubSelected) null else (finalPlayInfo.subTitleList.find { it.language.contains("eng", ignoreCase = true) } ?: finalPlayInfo.subTitleList.firstOrNull())
                isPlaying = true
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to change resource", e)
            } finally {
                isPlaybackLoading = false
            }
        }
    }

    // Toggle Favorite operation directly via cloud or local cache per provider
    fun toggleFavorite(subject: MovieSubject) {
        viewModelScope.launch {
            val cleanId = subject.id.removePrefix("castle_")
            val currentList = _cloudFavoritesCastle.value
            val isFav = currentList.any { it.id == cleanId || it.id == subject.id || it.id == "castle_$cleanId" }
            if (isLoggedIn) {
                val token = prefs.castleAuthToken?.takeIf { it.isNotBlank() } ?: ""
                val uid = prefs.castleUserId?.takeIf { it.isNotBlank() } ?: currentUserProfile?.userId ?: ""
                if (isFav) {
                    _cloudFavoritesCastle.value = currentList.filter { it.id != cleanId && it.id != subject.id && it.id != "castle_$cleanId" }
                    try {
                        CastleNetworkClient.removeFromWatchlist(cleanId, token, uid)
                    } catch (e: Exception) {
                        android.util.Log.w("MovieViewModel", "Castle removeFromWatchlist failed: ${e.message}")
                    }
                } else {
                    val newEntity = FavoriteEntity(
                        id = "castle_$cleanId",
                        name = subject.name,
                        poster = subject.poster,
                        isTvShow = subject.isTvShow,
                        rating = subject.rating,
                        year = subject.year
                    )
                    _cloudFavoritesCastle.value = listOf(newEntity) + currentList
                    try {
                        CastleNetworkClient.addToWatchlist(cleanId, token, uid)
                    } catch (e: Exception) {
                        android.util.Log.w("MovieViewModel", "Castle addToWatchlist failed: ${e.message}")
                    }
                }
            } else {
                val localId = "castle_$cleanId"
                val isLocalFav = repository.isFavoriteDirect(localId) || repository.isFavoriteDirect(subject.id) || repository.isFavoriteDirect(cleanId)
                if (isLocalFav) {
                    repository.deleteFavorite(localId)
                    repository.deleteFavorite(subject.id)
                    repository.deleteFavorite(cleanId)
                } else {
                    repository.insertFavorite(
                        FavoriteEntity(
                            id = localId,
                            name = subject.name,
                            poster = subject.poster,
                            isTvShow = subject.isTvShow,
                            rating = subject.rating,
                            year = subject.year
                        )
                    )
                }
            }
        }
    }

    private fun syncLocalCastleFavoritesToCloud(token: String, uid: String) {
        viewModelScope.launch {
            try {
                val localFavs = repository.favorites.first().filter { it.id.startsWith("castle_") }
                localFavs.forEach { fav ->
                    val cleanId = fav.id.removePrefix("castle_")
                    try {
                        CastleNetworkClient.addToWatchlist(cleanId, token, uid)
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
            refreshWatchlist()
        }
    }

    fun refreshWatchlist() {
        if (!isLoggedIn) {
            return
        }
        viewModelScope.launch {
            try {
                val token = prefs.castleAuthToken?.takeIf { it.isNotBlank() } ?: ""
                val uid = prefs.castleUserId?.takeIf { it.isNotBlank() } ?: currentUserProfile?.userId ?: ""
                if (token.isNotBlank() && uid.isNotBlank()) {
                    val items = CastleNetworkClient.getWatchlist(token, uid, page = 1)
                    val favorites = items.map { movie ->
                        FavoriteEntity(
                            id = if (movie.id.startsWith("castle_")) movie.id else "castle_${movie.id}",
                            name = movie.name,
                            poster = movie.poster,
                            isTvShow = movie.isTvShow,
                            rating = movie.rating,
                            year = movie.year
                        )
                    }
                    _cloudFavoritesCastle.value = favorites
                }
            } catch (e: Exception) {
                android.util.Log.e("MovieViewModel", "Failed to refresh watchlist", e)
            }
        }
    }

    fun isFavoriteFlow(id: String): Flow<Boolean> {
        val cleanId = id.removePrefix("castle_")
        return favoritesList.map { list ->
            list.any {
                it.id == id || it.id == "castle_$cleanId" || it.id.removePrefix("castle_") == cleanId
            }
        }
    }

    fun updatePlaybackProgress(positionMs: Long, durationMs: Long) =
        playerViewModel.updatePlaybackProgress(
            subject = selectedSubject,
            selectedResource = selectedResource,
            isCastle = isCastle,
            positionMs = positionMs,
            durationMs = durationMs
        )

    fun deleteHistoryItem(id: String) {
        viewModelScope.launch {
            deleteHistoryItemInternal(id)
        }
    }

    fun deleteHistoryForSubject(subjectId: String, episodesList: List<HistoryEntity>) {
        val cleanSubjectId = subjectId.removePrefix("castle_")
        viewModelScope.launch {
            repository.deleteHistoryBySubject("castle_$cleanSubjectId")
            episodesList.forEach { item ->
                val cleanItemId = item.id.removePrefix("castle_")
                repository.deleteHistory(item.id)
                repository.deleteHistory("castle_$cleanItemId")
            }
        }
    }

    private suspend fun deleteHistoryItemInternal(id: String) {
        val clean = id.removePrefix("castle_")
        repository.deleteHistory(id)
        repository.deleteHistory("castle_$clean")
    }

    private fun parseErrorMessage(e: Exception): String {
        if (e is retrofit2.HttpException) {
            try {
                val errorBody = e.response()?.errorBody()?.string()
                if (!errorBody.isNullOrEmpty()) {
                    val moshi = com.squareup.moshi.Moshi.Builder().build()
                    val adapter = moshi.adapter(Map::class.java)
                    val parsed = adapter.fromJson(errorBody)
                    val detail = parsed?.get("detail") as? String
                    if (!detail.isNullOrEmpty()) {
                        return detail
                    }
                    val message = parsed?.get("message") as? String
                    if (!message.isNullOrEmpty()) {
                        return message
                    }
                }
            } catch (ignored: Exception) {}
        }
        return e.message ?: "Network error"
    }

    fun playNextEpisode() = playerViewModel.playNextEpisode(episodesList) { selectEpisode(it) }

    fun playPreviousEpisode() = playerViewModel.playPreviousEpisode(episodesList) { selectEpisode(it) }
    private fun parseMaxSeasonFromName(name: String): Int? {
        val rangeRegex = Regex("""S(\d+)-S?(\d+)""", RegexOption.IGNORE_CASE)
        val rangeMatch = rangeRegex.find(name)
        if (rangeMatch != null) {
            return rangeMatch.groupValues[2].toIntOrNull()
        }
        val singleRegex = Regex("""(?:Season|S)\s*(\d+)""", RegexOption.IGNORE_CASE)
        val singleMatches = singleRegex.findAll(name).mapNotNull { it.groupValues[1].toIntOrNull() }.toList()
        if (singleMatches.isNotEmpty()) {
            return singleMatches.maxOrNull()
        }
        return null
    }
}
