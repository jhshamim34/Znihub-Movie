package com.example.data.repository

import com.example.data.local.FavoriteEntity
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDao
import com.example.data.model.CategorySection
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.MovieSubjectAdapter
import com.example.data.model.PlayInfo
import com.example.data.model.RankingCategory
import com.example.data.model.SubtitleItem
import com.example.data.network.CastleNetworkClient
import com.example.data.network.PikaShowNetworkClient
import com.example.data.network.MultiMovieNetworkClient
import com.example.data.network.TmdbOttService
import com.example.data.preferences.PreferencesManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class MovieRepository(
    private val dao: MovieDao,
    private val prefs: PreferencesManager? = null
) {
    val favorites: Flow<List<FavoriteEntity>> = dao.getAllFavorites()
    val history: Flow<List<HistoryEntity>> = dao.getAllHistory()

    suspend fun insertFavorite(favorite: FavoriteEntity) = withContext(Dispatchers.IO) {
        dao.insertFavorite(favorite)
    }

    suspend fun deleteFavorite(id: String) = withContext(Dispatchers.IO) {
        dao.deleteFavoriteById(id)
    }

    suspend fun syncFavorites(favorites: List<FavoriteEntity>) = withContext(Dispatchers.IO) {
        dao.syncFavorites(favorites)
    }

    fun isFavorite(id: String): Flow<Boolean> = dao.isFavorite(id)
    suspend fun isFavoriteDirect(id: String): Boolean = withContext(Dispatchers.IO) {
        dao.isFavoriteDirect(id)
    }

    suspend fun insertHistory(history: HistoryEntity) = withContext(Dispatchers.IO) {
        dao.insertHistory(history)
    }

    suspend fun deleteHistory(id: String) = withContext(Dispatchers.IO) {
        dao.deleteHistoryById(id)
    }

    suspend fun deleteHistoryBySubject(subjectId: String) = withContext(Dispatchers.IO) {
        val clean = subjectId.removePrefix("castle_").removePrefix("pikashow_")
        dao.deleteHistoryBySubject(subjectId, "castle_$clean", "castle_$clean")
    }

    suspend fun getHistoryById(id: String): HistoryEntity? = withContext(Dispatchers.IO) {
        dao.getHistoryById(id)
    }

    suspend fun getAllHistoryDirect(): List<HistoryEntity> = withContext(Dispatchers.IO) {
        dao.getAllHistoryDirect()
    }

    val isCastle: Boolean
        get() = prefs?.isCastle != false

    private val detailCache = ConcurrentHashMap<String, MovieSubject>()
    private val memoryTrendingCache = ConcurrentHashMap<String, List<MovieSubject>>()
    private val memoryCategoryCache = ConcurrentHashMap<String, List<MovieSubject>>()
    private val memorySectionsCache = ConcurrentHashMap<String, List<CategorySection>>()

    private val moshi = Moshi.Builder()
        .add(MovieSubjectAdapter())
        .build()
    private val sectionsListAdapter = moshi.adapter<List<CategorySection>>(
        Types.newParameterizedType(List::class.java, CategorySection::class.java)
    )
    private val moviesListAdapter = moshi.adapter<List<MovieSubject>>(
        Types.newParameterizedType(List::class.java, MovieSubject::class.java)
    )

    private fun getCacheFile(filename: String): File? {
        val dir = prefs?.context?.cacheDir ?: return null
        return File(dir, filename)
    }

    private fun saveSectionsToDisk(key: String, sections: List<CategorySection>) {
        try {
            val file = getCacheFile("feed_sec_${key}.json") ?: return
            file.writeText(sectionsListAdapter.toJson(sections))
        } catch (_: Exception) {}
    }

    private fun loadSectionsFromDisk(key: String): List<CategorySection>? {
        return try {
            val file = getCacheFile("feed_sec_${key}.json") ?: return null
            if (!file.exists()) return null
            val json = file.readText()
            if (json.isBlank()) return null
            sectionsListAdapter.fromJson(json)
        } catch (_: Exception) {
            null
        }
    }

    private fun saveMoviesToDisk(key: String, items: List<MovieSubject>) {
        try {
            val file = getCacheFile("feed_mov_${key}.json") ?: return
            file.writeText(moviesListAdapter.toJson(items))
        } catch (_: Exception) {}
    }

    private fun loadMoviesFromDisk(key: String): List<MovieSubject>? {
        return try {
            val file = getCacheFile("feed_mov_${key}.json") ?: return null
            if (!file.exists()) return null
            val json = file.readText()
            if (json.isBlank()) return null
            moviesListAdapter.fromJson(json)
        } catch (_: Exception) {
            null
        }
    }

    val providerCacheKey: String
        get() = prefs?.activeProvider ?: "castle"

    fun clearFeedCache(clearDisk: Boolean = true) {
        memoryCategoryCache.clear()
        memorySectionsCache.clear()
        memoryTrendingCache.clear()
        if (clearDisk) {
            try {
                val dir = prefs?.context?.cacheDir
                dir?.listFiles()?.forEach { file ->
                    if (file.name.startsWith("feed_sec_") ||
                        file.name.startsWith("feed_mov_") ||
                        file.name.startsWith("feed_trending")
                    ) {
                        file.delete()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun getCachedCategorySections(categoryId: Int): List<CategorySection> {
        val key = "${providerCacheKey}_$categoryId"
        val mem = memorySectionsCache[key]
        if (!mem.isNullOrEmpty() && (!isCastle || mem.size > 1 || categoryId == 0)) return mem
        val disk = loadSectionsFromDisk(key)
        if (!disk.isNullOrEmpty() && (!isCastle || disk.size > 1 || categoryId == 0)) {
            memorySectionsCache[key] = disk
            return disk
        }
        return emptyList()
    }

    fun getCachedCategoryList(categoryId: Int): List<MovieSubject> {
        val key = "${providerCacheKey}_$categoryId"
        val mem = memoryCategoryCache[key]
        if (!mem.isNullOrEmpty()) return mem
        val disk = loadMoviesFromDisk(key)
        if (!disk.isNullOrEmpty()) {
            memoryCategoryCache[key] = disk
            return disk
        }
        return emptyList()
    }

    fun getCachedTrending(): List<MovieSubject> {
        val key = providerCacheKey
        val mem = memoryTrendingCache[key]
        if (!mem.isNullOrEmpty()) return mem
        val disk = loadMoviesFromDisk("trending_$key")
        if (!disk.isNullOrEmpty()) {
            memoryTrendingCache[key] = disk
            return disk
        }
        return emptyList()
    }

    suspend fun getTrending(page: Int = 1, @Suppress("UNUSED_PARAMETER") pageSize: Int = 20): List<MovieSubject> =
        withContext(Dispatchers.IO) {
            val providerKey = providerCacheKey
            val cached = if (page == 1) getCachedTrending() else emptyList()
            try {
                val homeSec = getCategorySections(0, 1)
                val bannerSec = homeSec.firstOrNull { it.type == "BANNER" }
                val list = bannerSec?.items ?: homeSec.firstOrNull()?.items ?: emptyList()
                if (list.isNotEmpty()) {
                    memoryTrendingCache[providerKey] = list
                    if (page == 1) saveMoviesToDisk("trending_$providerKey", list)
                }
                if (list.isNotEmpty()) list else cached
            } catch (_: Exception) {
                cached.ifEmpty { memoryTrendingCache[providerKey] ?: emptyList() }
            }
        }

    suspend fun getPlaylistContent(
        label: String = "",
        category: String = "",
        recType: String = "",
        topIds: String = "",
        tabId: Int = 0,
        page: Int = 1,
        perPage: Int = 50
    ): List<MovieSubject> = emptyList()

    suspend fun getGenreTop(
        type: String,
        page: Int = 1,
        perPage: Int = 50
    ): List<MovieSubject> = emptyList()

    suspend fun getRankingListWithCategories(
        tabId: Int = 2,
        categoryType: String = "all",
        rankingListId: String? = null,
        page: Int = 1,
        perPage: Int = 100
    ): Pair<List<MovieSubject>, List<RankingCategory>> = Pair(emptyList(), emptyList())

    suspend fun getDetailRec(subjectId: String): List<MovieSubject> = withContext(Dispatchers.IO) {
        try {
            CastleNetworkClient.getRecommendations(subjectId)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getCategorySections(categoryId: Int, page: Int = 1, @Suppress("UNUSED_PARAMETER") pageSize: Int = 50): List<CategorySection> =
        withContext(Dispatchers.IO) {
            val providerKey = providerCacheKey
            val cacheKey = "${providerKey}_$categoryId"
            val cached = if (page == 1) getCachedCategorySections(categoryId) else (memorySectionsCache[cacheKey] ?: emptyList())
            try {
                val sections = if (prefs?.activeProvider == PreferencesManager.PROVIDER_MULTIMOVIE) MultiMovieNetworkClient.getCategorySections(categoryId, page) else CastleNetworkClient.getCategorySections(categoryId, page)
                if (sections.isNotEmpty()) {
                    memorySectionsCache[cacheKey] = sections
                    if (page == 1) saveSectionsToDisk(cacheKey, sections)
                    sections
                } else cached
            } catch (_: Exception) {
                cached
            }
        }

    suspend fun getCategoryList(categoryId: Int, page: Int = 1, pageSize: Int = 50): List<MovieSubject> =
        withContext(Dispatchers.IO) {
            val providerKey = providerCacheKey
            val cacheKey = "${providerKey}_$categoryId"
            val cached = if (page == 1) getCachedCategoryList(categoryId) else (memoryCategoryCache[cacheKey] ?: emptyList())
            val sections = getCategorySections(categoryId, page, pageSize)
            val allItems = sections.flatMap { it.items }
            if (allItems.isNotEmpty()) {
                memoryCategoryCache[cacheKey] = allItems
                if (page == 1) saveMoviesToDisk(cacheKey, allItems)
                allItems
            } else {
                cached
            }
        }

    fun getCachedDetail(subjectId: String): MovieSubject? = detailCache[subjectId]

    fun getCachedEpisodes(subjectId: String, season: Int): List<Episode> {
        val detail = detailCache[subjectId] ?: return emptyList()
        val seasonInfo = detail.seasonList.find { it.season == season } ?: return emptyList()
        return seasonInfo.episodeList.map { epInfo ->
            Episode(
                episodeId = "${subjectId}_S${season}_E${epInfo.episode}",
                title = epInfo.title.ifEmpty { "Episode ${epInfo.episode}" },
                episodeNumber = epInfo.episode,
                seasonNumber = season,
                stillPath = epInfo.stillPath
            )
        }
    }

    private fun isPikaShowSubject(subjectId: String): Boolean = subjectId.startsWith("pikashow_")\n    private fun isMultiMovieSubject(subjectId: String): Boolean = subjectId.startsWith("multimovie_")

    suspend fun getDetail(subjectId: String): MovieSubject? = withContext(Dispatchers.IO) {
        detailCache[subjectId]?.let { return@withContext it }

        val res = when {
            isPikaShowSubject(subjectId) -> PikaShowNetworkClient.getDetail(subjectId)
            isMultiMovieSubject(subjectId) -> MultiMovieNetworkClient.getDetail(subjectId)
            else -> CastleNetworkClient.getDetail(subjectId)
        }
        if (res != null) {
            detailCache[subjectId] = res
            detailCache[res.id] = res
        }
        res
    }

    suspend fun getEpisodes(subjectId: String, season: Int): List<Episode> = withContext(Dispatchers.IO) {
        when {
            isPikaShowSubject(subjectId) -> PikaShowNetworkClient.getEpisodes(subjectId, season)
            isMultiMovieSubject(subjectId) -> MultiMovieNetworkClient.getEpisodes(subjectId, season)
            else -> CastleNetworkClient.getEpisodes(subjectId, season)
        }
    }

    suspend fun getPlayInfo(
        subjectId: String,
        season: Int,
        episode: Int,
        @Suppress("UNUSED_PARAMETER") quality: String = "1080p",
        resourceId: String? = null
    ): PlayInfo = withContext(Dispatchers.IO) {
        val raw = when {
            isPikaShowSubject(subjectId) -> PikaShowNetworkClient.getPlayInfo(subjectId, season, episode, resourceId)
            isMultiMovieSubject(subjectId) -> MultiMovieNetworkClient.getPlayInfo(subjectId, season, episode)
            else -> CastleNetworkClient.getPlayInfo(subjectId, episode, season, resourceId)
        }
        raw.copy(subTitleList = deduplicateSubtitles(raw.subTitleList))
    }

    private fun deduplicateSubtitles(subtitles: List<SubtitleItem>): List<SubtitleItem> {
        if (subtitles.isEmpty()) return emptyList()
        val seenUrls = mutableSetOf<String>()
        val deduped = mutableListOf<SubtitleItem>()
        for (sub in subtitles) {
            val cleanUrl = sub.url.trim()
            if (cleanUrl.isEmpty()) continue
            if (seenUrls.add(cleanUrl.lowercase())) {
                val mappedLang = com.example.ui.screens.mapLanguageCodeToName(sub.language.trim().ifBlank { "Track" })
                deduped.add(sub.copy(language = mappedLang, url = cleanUrl))
            }
        }
        val langCounts = mutableMapOf<String, Int>()
        return deduped.map { sub ->
            val key = sub.language.lowercase()
            val count = langCounts.getOrDefault(key, 0) + 1
            langCounts[key] = count
            if (count > 1) sub.copy(language = "${sub.language} ($count)") else sub
        }
    }

    suspend fun search(query: String, page: Int = 1): List<MovieSubject> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()
        try {
            if (prefs?.activeProvider == PreferencesManager.PROVIDER_MULTIMOVIE) MultiMovieNetworkClient.search(cleanQuery, page) else CastleNetworkClient.search(cleanQuery, page)
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun getSearchSuggestions(query: String? = null): List<String> = withContext(Dispatchers.IO) {
        val cleanQuery = query?.trim()
        if (!cleanQuery.isNullOrEmpty()) {
            return@withContext try {
                TmdbOttService.searchSuggestions(cleanQuery, animeOnly = false)
            } catch (_: Exception) {
                emptyList()
            }
        }
        listOf(
            "Mirzapur",
            "Panchayat",
            "Naruto: Shippuden",
            "Demon Slayer: Kimetsu no Yaiba",
            "Jujutsu Kaisen",
            "Kalki 2898 AD",
            "Jawan",
            "Pushpa: The Rise",
            "Stree 2",
            "Kota Factory",
            "Money Heist",
            "Squid Game",
            "Stranger Things"
        )
    }

    fun clearCaches() {
        detailCache.clear()
        memoryTrendingCache.clear()
        memoryCategoryCache.clear()
        memorySectionsCache.clear()
        CastleNetworkClient.clearCache()
    }
}
