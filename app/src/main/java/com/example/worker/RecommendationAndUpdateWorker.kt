package com.example.worker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.MovieSubject
import com.example.data.network.AppDohDns
import com.example.data.network.CastleNetworkClient
import com.example.data.network.TmdbOttService
import com.example.data.preferences.PreferencesManager
import com.example.util.AppNotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

class RecommendationAndUpdateWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        private const val TAG = "RecUpdateWorker"
        private const val UNIQUE_WORK_NAME = "znihub_periodic_notif_check"
        private const val IMMEDIATE_WORK_NAME = "znihub_immediate_notif_check"
        private const val REC_COOLDOWN_MS = 3L * 60 * 60 * 1000
        private const val REC_JITTER_GRACE_MS = 15L * 60 * 1000

        fun schedule(context: Context, @Suppress("UNUSED_PARAMETER") history: List<HistoryEntity> = emptyList()) {
            val wm = WorkManager.getInstance(context)
            val prefs = PreferencesManager(context)
            val now = System.currentTimeMillis()
            val lastSent = prefs.lastRecommendationNotificationTime
            val initialDelayMinutes = if (lastSent <= 0L) {
                10L
            } else {
                val elapsed = (now - lastSent).coerceAtLeast(0L)
                val remaining = (REC_COOLDOWN_MS - elapsed).coerceAtLeast(10L * 60 * 1000L)
                TimeUnit.MILLISECONDS.toMinutes(remaining).coerceIn(10L, 180L)
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<RecommendationAndUpdateWorker>(3, TimeUnit.HOURS)
                .setConstraints(constraints)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )

            NotificationAlarmReceiver.scheduleNextAlarm(
                context,
                TimeUnit.MINUTES.toMillis(initialDelayMinutes)
            )
        }

        fun enqueueImmediateCheck(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = OneTimeWorkRequestBuilder<RecommendationAndUpdateWorker>()
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!AppNotificationHelper.hasNotificationPermission(applicationContext)) {
            return@withContext Result.success()
        }

        try {
            AppDohDns.init(applicationContext)
        } catch (_: Exception) {}

        val prefs = PreferencesManager(applicationContext)

        if (prefs.notificationsRecommendationsEnabled) {
            val now = System.currentTimeMillis()
            if (now - prefs.lastRecommendationNotificationTime >= (REC_COOLDOWN_MS - REC_JITTER_GRACE_MS)) {
                checkAndNotifyNewRelease(prefs)
            }
        }

        NotificationAlarmReceiver.scheduleNextAlarm(applicationContext)
        Result.success()
    }

    private suspend fun checkAndNotifyNewRelease(prefs: PreferencesManager) {
        try {
            val dao = MovieDatabase.getDatabase(applicationContext).movieDao()
            val history = dao.getAllHistoryDirect()

            val now = System.currentTimeMillis()
            val fourteenDaysMs = 14L * 24 * 60 * 60 * 1000
            val meaningfulHistory = history.filter { item ->
                item.totalTime <= 0L || (item.seeTime.toFloat() / item.totalTime.toFloat()) >= 0.10f
            }

            var tvScore = 0.0
            var movieScore = 0.0

            for (item in meaningfulHistory) {
                val completion = if (item.totalTime > 0L) (item.seeTime.toFloat() / item.totalTime.toFloat()) else 0.5f
                val completionWeight = if (completion >= 0.70f) 2.0 else 1.0
                val recencyWeight = if (now - item.timestamp <= fourteenDaysMs) 1.5 else 1.0
                val weight = completionWeight * recencyWeight
                if (item.isTvShow) tvScore += weight else movieScore += weight
            }

            val preferTv = tvScore > movieScore

            val genreCounts = mutableMapOf<Int, Int>()
            val langCounts = mutableMapOf<String, Int>()
            val distinctTitles = meaningfulHistory.distinctBy { it.subjectId }.take(3)
            for (item in distinctTitles) {
                val (genres, lang) = TmdbOttService.fetchTitleMetadata(item.name, item.isTvShow)
                for (g in genres) {
                    genreCounts[g] = (genreCounts[g] ?: 0) + 1
                }
                if (!lang.isNullOrBlank() && lang != "en") {
                    langCounts[lang] = (langCounts[lang] ?: 0) + 1
                }
            }

            val topGenres = genreCounts.entries.sortedByDescending { it.value }.map { it.key }.take(2)
            val topLang = langCounts.entries.maxByOrNull { it.value }?.key

            val candidates = TmdbOttService.discoverRecentReleases(
                isTv = preferTv,
                genreIds = topGenres,
                language = topLang,
                isAnime = false
            )
            if (candidates.isEmpty()) return

            val watchedNames = history.map { normalizeTitle(it.name) }.toSet()
            val alreadyNotified = prefs.getNotifiedRecommendationIds()

            for (candidate in candidates.take(12)) {
                val norm = normalizeTitle(candidate.name)
                if (norm.isBlank() || norm in watchedNames || candidate.id in alreadyNotified || norm in alreadyNotified) {
                    continue
                }

                val match = findAvailableProviderMatch(candidate)
                if (match != null) {
                    val (provider, matchedSubject) = match
                    val subtitle = buildString {
                        if (!candidate.rating.isNullOrBlank()) append("★ ${candidate.rating} • ")
                        append("Now streaming on Castle")
                    }
                    AppNotificationHelper.showNewReleaseNotification(
                        context = applicationContext,
                        subjectId = matchedSubject.id,
                        title = candidate.name,
                        subtitle = subtitle,
                        posterUrl = candidate.poster.ifBlank { matchedSubject.poster },
                        isTvShow = candidate.isTvShow,
                        provider = provider
                    )
                    prefs.addNotifiedRecommendationId(candidate.id)
                    prefs.addNotifiedRecommendationId(norm)
                    prefs.lastRecommendationNotificationTime = now
                    break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Background recommendation check failed: ${e.message}")
        }
    }

    private suspend fun findAvailableProviderMatch(
        candidate: MovieSubject
    ): Pair<String, MovieSubject>? {
        val providerOrder = listOf(PreferencesManager.PROVIDER_CASTLE)

        val normTarget = normalizeTitle(candidate.name)
        for (provider in providerOrder) {
            try {
                when (provider) {
                    PreferencesManager.PROVIDER_CASTLE -> {
                        val results = CastleNetworkClient.search(candidate.name, 1)
                        val matched = results.firstOrNull {
                            val n = normalizeTitle(it.name)
                            n == normTarget || n.contains(normTarget) || normTarget.contains(n)
                        }
                        if (matched != null) return Pair(PreferencesManager.PROVIDER_CASTLE, matched)
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun normalizeTitle(title: String): String =
        title.lowercase().replace(Regex("[^a-z0-9]"), "")
}
