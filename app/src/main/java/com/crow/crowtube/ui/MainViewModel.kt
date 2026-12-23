package com.crow.crowtube.ui

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kiulian.downloader.YoutubeDownloader
import com.github.kiulian.downloader.download.DownloadOptions
import com.github.kiulian.downloader.model.videos.VideoInfo
import com.github.kiulian.downloader.model.videos.formats.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class VideoInfoData(
    val videoId: String = "",
    val title: String = "",
    val author: String = "",
    val thumbnailUrl: String = "",
    val duration: String = "",
    val viewCount: String = "",
    val formats: List<VideoFormat> = emptyList()
)

data class VideoFormat(
    val itag: String,
    val label: String,
    val fileSize: String,
    val url: String
)

sealed class UiState {
    object Idle : UiState()
    object Loading : UiState()
    data class Success(val info: VideoInfoData) : UiState()
    data class Downloading(val info: VideoInfoData) : UiState()
    object DownloadComplete : UiState()
    data class Error(val message: String) : UiState()
}

class MainViewModel : ViewModel() {
    private val _uiState = MutableStateFlow<UiState>(UiState.Idle)
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    var query = MutableStateFlow("")

    private val downloader = YoutubeDownloader.create()

    fun onQueryChange(newQuery: String) {
        query.value = newQuery
    }

    fun searchVideo(url: String) {
        if (url.isBlank()) return

        viewModelScope.launch {
            _uiState.value = UiState.Loading
            try {
                val videoInfo: VideoInfo = withContext(Dispatchers.IO) {
                    downloader.videoInfo(url)
                }

                val details = videoInfo.details()
                val formats = videoInfo.formats().map { format ->
                    VideoFormat(
                        itag = format.itag().id().toString(),
                        label = buildQualityLabel(format),
                        fileSize = format.contentLength().let {
                            if (it > 0) formatBytes(it) else ""
                        },
                        url = format.url()
                    )
                }.distinctBy { it.itag }

                val info = VideoInfoData(
                    videoId = details.videoId(),
                    title = details.title(),
                    author = details.author(),
                    thumbnailUrl = details.thumbnails().firstOrNull()?.url() ?: "",
                    duration = formatDuration(details.lengthSeconds()),
                    viewCount = formatViewCount(details.viewCount()),
                    formats = formats
                )

                _uiState.value = UiState.Success(info)
            } catch (e: Exception) {
                _uiState.value = UiState.Error(
                    e.message ?: "حصل خطأ غير متوقع. تأكد من اتصالك بالإنترنت."
                )
            }
        }
    }

    fun downloadVideo(info: VideoInfoData, quality: String, context: Context) {
        viewModelScope.launch {
            _uiState.value = UiState.Downloading(info)
            try {
                val videoInfo: VideoInfo = withContext(Dispatchers.IO) {
                    downloader.videoInfo(info.videoId)
                }

                val format = videoInfo.formats().find { it.itag().id().toString() == quality }
                if (format != null) {
                    val fileName = "${sanitizeFileName(info.title)}.${format.format().extension().value()}"
                    val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val outputFile = File(downloadsDir, fileName)

                    withContext(Dispatchers.IO) {
                        downloader.download(format, outputFile.toPath(), DownloadOptions.defaults())
                    }

                    _uiState.value = UiState.DownloadComplete
                } else {
                    _uiState.value = UiState.Error("لم يتم العثور على الجودة المطلوبة")
                }
            } catch (e: Exception) {
                _uiState.value = UiState.Error("فشل التحميل: ${e.message}")
            }
        }
    }

    private fun buildQualityLabel(format: Format): String {
        val quality = format.videoQuality()
        val ext = format.format().extension().value()
        return if (quality != com.github.kiulian.downloader.model.videos.formats.VideoQuality.UNKNOWN) {
            "${quality.name} - $ext"
        } else {
            "${format.format().name} - $ext"
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("""[<>:"/\\|?*]"""), "_")
            .take(200)
    }

    private fun formatDuration(seconds: Int): String {
        val mins = seconds / 60
        val secs = seconds % 60
        val hrs = mins / 60
        val remainingMins = mins % 60
        return if (hrs > 0) {
            "%d:%02d:%02d".format(hrs, remainingMins, secs)
        } else {
            "%d:%02d".format(remainingMins, secs)
        }
    }

    private fun formatViewCount(count: Int): String {
        return when {
            count >= 1_000_000 -> "%.1fM مشاهدة".format(count / 1_000_000.0)
            count >= 1_000 -> "%.1fK مشاهدة".format(count / 1_000.0)
            count > 0 -> "$count مشاهدة"
            else -> ""
        }
    }

    private fun formatBytes(bytes: Long): String {
        return when {
            bytes >= 1_073_741_824 -> "%.1f GB".format(bytes / 1_073_741_824.0)
            bytes >= 1_048_576 -> "%.1f MB".format(bytes / 1_048_576.0)
            bytes >= 1_024 -> "%.1f KB".format(bytes / 1_024.0)
            else -> "$bytes B"
        }
    }
}
