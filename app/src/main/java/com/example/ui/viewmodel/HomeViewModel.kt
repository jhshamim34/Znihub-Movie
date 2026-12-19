package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.MovieDatabase
import com.example.data.model.CategorySection
import com.example.data.model.MovieSubject
import com.example.data.model.RankingCategory
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    private val repository = MovieRepository(
        database.movieDao(),
        prefs
    )

    var selectedCategoryTab by mutableStateOf(0)
    var isDashboardLoading by mutableStateOf(false)
    var isCategoryLoading by mutableStateOf(false)
    var isSearching by mutableStateOf(false)
    var searchQuery by mutableStateOf("")
    var searchPage by mutableStateOf(1)
        private set
    var isSearchLoadingMore by mutableStateOf(false)
        private set
    var canSearchLoadMore by mutableStateOf(true)
        private set

    private val _trendingMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val trendingMovies: StateFlow<List<MovieSubject>> = _trendingMovies.asStateFlow()

    private val _categoryMovies = MutableStateFlow<List<MovieSubject>>(emptyList())
    val categoryMovies: StateFlow<List<MovieSubject>> = _categoryMovies.asStateFlow()

    private val _categorySections = MutableStateFlow<List<CategorySection>>(emptyList())
    val categorySections: StateFlow<List<CategorySection>> = _categorySections.asStateFlow()

    private val _searchResults = MutableStateFlow<List<MovieSubject>>(emptyList())
    val searchResults: StateFlow<List<MovieSubject>> = _searchResults.asStateFlow()

    private val _searchSuggestions = MutableStateFlow<List<String>>(emptyList())
    val searchSuggestions: StateFlow<List<String>> = _searchSuggestions.asStateFlow()

    val categoryCache = mutableMapOf<String, List<MovieSubject>>()
    val categorySectionsCache = mutableMapOf<String, List<CategorySection>>()

    private val currentProviderKey: String
        get() = prefs.activeProvider

    private val defaultCastleCategories = listOf(0 to "Home", 2 to "Movies", 1 to "Series", 5 to "Anime")

    val defaultCategories: List<Pair<Int, String>>
        get() = defaultCastleCategories

    private val _activeCategories = MutableStateFlow(defaultCategories)
    val activeCategories: StateFlow<List<Pair<Int, String>>> = _activeCategories.asStateFlow()

    private var searchJob: Job? = null

    fun clearAllFeeds() {
        _trendingMovies.value = emptyList()
        _categoryMovies.value = emptyList()
        _categorySections.value = emptyList()
        _searchResults.value = emptyList()
        categoryCache.clear()
        categorySectionsCache.clear()
    }

    fun applyFeedSnapshot(
        trending: List<MovieSubject>,
        categories: List<MovieSubject>,
        sections: List<CategorySection>
    ) {
        _categoryMovies.value = categories
        _categorySections.value = sections
        _trendingMovies.value = trending
    }

    fun refreshAllTabs(forceNetwork: Boolean = true) {
        val currentTab = selectedCategoryTab
        if (currentTab == 0) {
            loadDashboardContent(forceNetwork = forceNetwork)
        } else {
            loadCategoryList(currentTab, forceNetwork = forceNetwork)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val trending = repository.getTrending(1, 20)
                    if (trending.isNotEmpty()) _trendingMovies.value = trending
                } catch (_: Exception) {}
            }
        }

        viewModelScope.launch {
            val otherTabs = _activeCategories.value
                .map { it.first }
                .filter { it != currentTab }

            otherTabs.forEach { tabId ->
                launch(Dispatchers.IO) {
                    try {
                        val (catList, catSec) = coroutineScope {
                            val listDef = async { repository.getCategoryList(tabId, 1, 50) }
                            val secDef = async { repository.getCategorySections(tabId, 1, 50) }
                            Pair(listDef.await(), secDef.await())
                        }
                        if (catList.isNotEmpty()) {
                            categoryCache["${currentProviderKey}_$tabId"] = catList
                        }
                        if (catSec.isNotEmpty()) {
                            categorySectionsCache["${currentProviderKey}_$tabId"] = catSec
                        }
                    } catch (_: Exception) {}
                }
            }
            loadSearchSuggestions()
        }
    }

    fun loadActiveCategories(activeProvider: String = prefs.activeProvider) {
        val saved = prefs.getActiveCategories(activeProvider)
        if (saved != null) {
            try {
                val list = saved.split(",").mapNotNull {
                    val parts = it.split(":")
                    if (parts.size == 2) {
                        val id = parts[0].toInt()
                        val name = if (id == 0) "Home" else parts[1]
                        id to name
                    } else null
                }
                val combined = defaultCategories.toMutableList()
                list.forEach { savedCat ->
                    if (combined.none { it.first == savedCat.first }) {
                        combined.add(savedCat)
                    }
                }
                _activeCategories.value = combined
            } catch (_: Exception) {
                _activeCategories.value = defaultCategories
            }
        } else {
            _activeCategories.value = defaultCategories
        }
    }

    fun addCategory(id: Int, name: String) {
        val current = _activeCategories.value.toMutableList()
        if (current.none { it.first == id }) {
            current.add(id to name)
            saveActiveCategories(current)
            prefetchCategory(id)
        }
    }

    fun prefetchCategory(categoryId: Int) {
        if (categoryCache.containsKey("${currentProviderKey}_$categoryId") ||
            categorySectionsCache.containsKey("${currentProviderKey}_$categoryId")
        ) {
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cat = repository.getCategoryList(categoryId, 1, 50)
                val sec = repository.getCategorySections(categoryId, 1, 50)
                if (cat.isNotEmpty()) categoryCache["${currentProviderKey}_$categoryId"] = cat
                if (sec.isNotEmpty()) categorySectionsCache["${currentProviderKey}_$categoryId"] = sec
            } catch (e: Exception) {
                android.util.Log.w("HomeViewModel", "Background prefetch failed for category $categoryId: ${e.message}")
            }
        }
    }

    fun removeCategory(id: Int) {
        val current = _activeCategories.value.toMutableList()
        if (defaultCategories.none { it.first == id }) {
            current.removeAll { it.first == id }
            categoryCache.remove("${currentProviderKey}_$id")
            saveActiveCategories(current)
            if (selectedCategoryTab == id) {
                val fallbackCategory = current.firstOrNull()?.first ?: defaultCategories.first().first
                loadCategoryList(fallbackCategory)
            }
        }
    }

    private fun saveActiveCategories(list: List<Pair<Int, String>>) {
        _activeCategories.value = list
        val extraCategories = list.filter { cat -> defaultCategories.none { it.first == cat.first } }
        val toSave = extraCategories.joinToString(",") { "${it.first}:${it.second}" }
        prefs.setActiveCategories(toSave, prefs.activeProvider)
    }

    private var suggestionsJob: Job? = null

    fun loadSearchSuggestions(query: String? = null) {
        suggestionsJob?.cancel()
        suggestionsJob = viewModelScope.launch {
            if (!query.isNullOrBlank()) {
                delay(150)
            }
            try {
                _searchSuggestions.value = repository.getSearchSuggestions(query)
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load suggestions", e)
            }
        }
    }

    fun loadDashboardContent(@Suppress("UNUSED_PARAMETER") forceNetwork: Boolean = false) {
        val cachedSec = repository.getCachedCategorySections(selectedCategoryTab)
        val cachedCat = repository.getCachedCategoryList(selectedCategoryTab)
        val cachedTrending = repository.getCachedTrending()

        if (cachedSec.isNotEmpty() || cachedCat.isNotEmpty() || cachedTrending.isNotEmpty()) {
            if (cachedSec.isNotEmpty()) _categorySections.value = cachedSec
            if (cachedCat.isNotEmpty()) _categoryMovies.value = cachedCat
            if (cachedTrending.isNotEmpty()) _trendingMovies.value = cachedTrending
            isDashboardLoading = false
        } else {
            isDashboardLoading = true
            _categorySections.value = emptyList()
            _categoryMovies.value = emptyList()
            _trendingMovies.value = emptyList()
        }

        viewModelScope.launch {
            try {
                val (trending, categories, sections) = coroutineScope {
                    val trendingDeferred = async(Dispatchers.IO) { repository.getTrending(1, 20) }
                    val categoriesDeferred = async(Dispatchers.IO) { repository.getCategoryList(selectedCategoryTab, 1, 50) }
                    val sectionsDeferred = async(Dispatchers.IO) { repository.getCategorySections(selectedCategoryTab, 1, 50) }
                    Triple(trendingDeferred.await(), categoriesDeferred.await(), sectionsDeferred.await())
                }

                if (trending.isNotEmpty()) _trendingMovies.value = trending
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$selectedCategoryTab"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$selectedCategoryTab"] = sections
                    _categorySections.value = sections
                }

                val app = getApplication<Application>()
                val imgLoader = coil.Coil.imageLoader(app)
                (trending.take(15) + categories.take(20)).forEach { item ->
                    if (item.poster.isNotEmpty()) {
                        val optimalUrl = com.example.util.ImageOptimizer.getOptimalUrl(item.poster, 360)
                        val req = coil.request.ImageRequest.Builder(app)
                            .data(optimalUrl)
                            .memoryCacheKey(optimalUrl)
                            .diskCacheKey(optimalUrl)
                            .size(width = 330, height = 480)
                            .precision(coil.size.Precision.INEXACT)
                            .build()
                        imgLoader.enqueue(req)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load dashboard content", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    fun loadCategoryList(categoryId: Int, @Suppress("UNUSED_PARAMETER") forceNetwork: Boolean = false) {
        selectedCategoryTab = categoryId

        val cachedCat = repository.getCachedCategoryList(categoryId)
        val cachedSec = repository.getCachedCategorySections(categoryId)
        if (cachedCat.isNotEmpty()) {
            categoryCache["${currentProviderKey}_$categoryId"] = cachedCat
            _categoryMovies.value = cachedCat
        }
        if (cachedSec.isNotEmpty() && (!prefs.isCastle || cachedSec.size > 1 || categoryId == 0)) {
            categorySectionsCache["${currentProviderKey}_$categoryId"] = cachedSec
            _categorySections.value = cachedSec
        }

        if (cachedCat.isEmpty() && cachedSec.isEmpty()) {
            isCategoryLoading = true
            _categoryMovies.value = emptyList()
            _categorySections.value = emptyList()
        } else {
            isCategoryLoading = false
        }

        viewModelScope.launch {
            try {
                val (categories, sections) = coroutineScope {
                    val catDeferred = async(Dispatchers.IO) { repository.getCategoryList(categoryId, 1, 50) }
                    val secDeferred = async(Dispatchers.IO) { repository.getCategorySections(categoryId, 1, 50) }
                    Pair(catDeferred.await(), secDeferred.await())
                }
                if (categories.isNotEmpty()) {
                    categoryCache["${currentProviderKey}_$categoryId"] = categories
                    _categoryMovies.value = categories
                }
                if (sections.isNotEmpty()) {
                    categorySectionsCache["${currentProviderKey}_$categoryId"] = sections
                    _categorySections.value = sections
                }
            } catch (e: Exception) {
                android.util.Log.e("HomeViewModel", "Failed to load category list", e)
            } finally {
                isDashboardLoading = false
                isCategoryLoading = false
            }
        }
    }

    suspend fun getPlaylistContentForSection(section: CategorySection): List<MovieSubject> = section.items
    suspend fun getGenreTopForSection(section: CategorySection): List<MovieSubject> = section.items
    suspend fun getRankingListForSection(section: CategorySection): List<MovieSubject> = section.items
    suspend fun getRankingListWithCategoriesForSection(
        section: CategorySection,
        categoryTypeOverride: String? = null
    ): Pair<List<MovieSubject>, List<RankingCategory>> = Pair(section.items, emptyList())

    fun searchMovies(query: String, immediate: Boolean = false) {
        searchQuery = query
        searchPage = 1
        canSearchLoadMore = true
        searchJob?.cancel()

        if (query.isBlank()) {
            _searchResults.value = emptyList()
            isSearching = false
            loadSearchSuggestions(null)
            return
        }

        searchJob = viewModelScope.launch {
            if (!immediate) delay(350)
            isSearching = true
            try {
                loadSearchSuggestions(query)
                val results = repository.search(query, 1)
                _searchResults.value = results
                canSearchLoadMore = results.size >= 10
            } catch (_: CancellationException) {
            } catch (_: Exception) {
                _searchResults.value = emptyList()
            } finally {
                isSearching = false
            }
        }
    }

    fun loadMoreSearchResults() {
        val query = searchQuery
        if (query.isBlank() || isSearchLoadingMore || !canSearchLoadMore) return
        isSearchLoadingMore = true
        viewModelScope.launch {
            try {
                val nextPage = searchPage + 1
                val more = repository.search(query, nextPage)
                if (more.isNotEmpty()) {
                    searchPage = nextPage
                    val current = _searchResults.value.toMutableList()
                    val existingIds = current.map { it.id }.toSet()
                    val filtered = more.filter { !existingIds.contains(it.id) }
                    if (filtered.isNotEmpty()) {
                        current.addAll(filtered)
                        _searchResults.value = current
                    }
                    canSearchLoadMore = more.size >= 10
                } else {
                    canSearchLoadMore = false
                }
            } catch (_: Exception) {
                canSearchLoadMore = false
            } finally {
                isSearchLoadingMore = false
            }
        }
    }
}
