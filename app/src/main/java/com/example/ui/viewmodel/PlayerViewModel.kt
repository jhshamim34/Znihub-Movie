package com.example.ui.viewmodel

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.HistoryEntity
import com.example.data.local.MovieDatabase
import com.example.data.model.Episode
import com.example.data.model.MovieSubject
import com.example.data.model.PlayInfo
import com.example.data.model.ResourceDetector
import com.example.data.model.StreamItem
import com.example.data.model.SubtitleItem
import com.example.data.preferences.PreferencesManager
import com.example.data.repository.MovieRepository
import kotlinx.coroutines.launch

class PlayerViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = PreferencesManager(application)
    private val database = MovieDatabase.getDatabase(application)
    private val repository = MovieRepository(
        database.movieDao(),
        prefs
    )

    var currentEpisode by mutableStateOf<Episode?>(null)
    var playInfo by mutableStateOf<PlayInfo?>(null)
    var selectedStream by mutableStateOf<StreamItem?>(null)
    var selectedSubtitle by mutableStateOf<SubtitleItem?>(null)
    var isPlaying by mutableStateOf(false)
    var playbackProgressMs by mutableStateOf(0L)
    var isPlaybackLoading by mutableStateOf(false)
    var mediaDurationMs by mutableStateOf(0L)
    var isLiveTvPlaying by mutableStateOf(false)
    var defaultStreamQuality by mutableStateOf(prefs.defaultStreamQuality)

    fun setDefaultStreamQualityPref(quality: String) {
        defaultStreamQuality = quality
        prefs.defaultStreamQuality = quality
    }

    fun selectStreamByPreference(streamList: List<StreamItem>, preference: String): StreamItem? {
        if (streamList.isEmpty()) return null
        if (preference.equals("Auto", ignoreCase = true)) {
            val autoStream = streamList.find { it.quality.equals("Auto", ignoreCase = true) }
            if (autoStream != null) return autoStream
            return selectHighestQualityStream(streamList)
        }
        if (preference.equals("Highest", ignoreCase = true)) {
            return selectHighestQualityStream(streamList)
        }
        val prefDigits = preference.filter { it.isDigit() }.toIntOrNull()
        val exact = streamList.find {
            val qDigits = it.quality.filter { c -> c.isDigit() }.toIntOrNull()
            qDigits == prefDigits
        }
        if (exact != null) return exact
        if (prefDigits != null) {
            val nonAutoStreams = streamList.filter { it.quality.filter { c -> c.isDigit() }.isNotEmpty() }
            if (nonAutoStreams.isNotEmpty()) {
                return nonAutoStreams.minByOrNull {
                    val q = it.quality.filter { c -> c.isDigit() }.toIntOrNull() ?: 1080
                    kotlin.math.abs(q - prefDigits)
                }
            }
        }
        return streamList.firstOrNull()
    }

    fun selectHighestQualityStream(streamList: List<StreamItem>): StreamItem? {
        if (streamList.isEmpty()) return null
        return streamList.maxByOrNull { stream ->
            val q = stream.quality.lowercase()
            when {
                q.contains("4k") || q.contains("2160") -> 2160
                q.contains("1080") -> 1080
                q.contains("720") -> 720
                q.contains("480") -> 480
                q.contains("360") -> 360
                else -> q.filter { it.isDigit() }.toIntOrNull() ?: 0
            }
        } ?: streamList.firstOrNull()
    }

    fun updatePlaybackProgress(
        subject: MovieSubject?,
        @Suppress("UNUSED_PARAMETER") selectedResource: ResourceDetector?,
        isCastle: Boolean,
        positionMs: Long,
        durationMs: Long
    ) {
        if (isPlaybackLoading) return
        playbackProgressMs = positionMs
        mediaDurationMs = durationMs

        val targetSubject = subject ?: return
        val cleanSubjectId = targetSubject.id
            .removePrefix("castle_")
            .removePrefix("pikashow_")

        val prefix = when {
            targetSubject.id.startsWith("pikashow_") -> "pikashow"
            else -> "castle"
        }
        val id = if (targetSubject.isTvShow) {
            val ep = currentEpisode ?: return
            "${prefix}_${cleanSubjectId}_S${ep.seasonNumber}_E${ep.episodeNumber}"
        } else {
            "${prefix}_${cleanSubjectId}"
        }

        viewModelScope.launch {
            try {
                repository.insertHistory(
                    HistoryEntity(
                        id = id,
                        subjectId = "${prefix}_$cleanSubjectId",
                        name = targetSubject.name,
                        poster = targetSubject.poster,
                        isTvShow = targetSubject.isTvShow,
                        season = if (targetSubject.isTvShow) currentEpisode?.seasonNumber ?: 1 else 0,
                        episode = if (targetSubject.isTvShow) currentEpisode?.episodeNumber ?: 1 else 0,
                        seeTime = positionMs,
                        totalTime = durationMs
                    )
                )
            } catch (_: Exception) {}
        }
    }

    fun playNextEpisode(episodesList: List<Episode>, onSelectEpisode: (Episode) -> Unit) {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex != -1 && currentIndex < episodesList.size - 1) {
            onSelectEpisode(episodesList[currentIndex + 1])
        }
    }

    fun playPreviousEpisode(episodesList: List<Episode>, onSelectEpisode: (Episode) -> Unit) {
        val current = currentEpisode ?: return
        val currentIndex = episodesList.indexOfFirst { it.episodeNumber == current.episodeNumber }
        if (currentIndex > 0) {
            onSelectEpisode(episodesList[currentIndex - 1])
        }
    }
}
