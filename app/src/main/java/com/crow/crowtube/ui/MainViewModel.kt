package com.crow.crowtube.ui

import android.content.Context
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.kiulian.downloader.YoutubeDownloader
import com.github.kiulian.downloader.model.videos.VideoInfo
import com.github.kiulian.downloader.model.videos.formats.Format
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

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

    private val downloader = YoutubeDownloader()

    fun onQueryChange(newQuery: String) {
        query.value = newQuery
    }

    fun searchVideo(url: String) {
        if (url.isBlank()) return

        viewModelScope.launch {
            _uiState.value = UiState.Loading
            try {
                val videoId = extractVideoId(url)
                if (videoId == null) {
                    _uiState.value = UiState.Error("رابط يوتيوب غير صالح. تأكد من الرابط وحاول مجدداً.")
                    return@launch
                }

                val request = com.github.kiulian.downloader.downloader.request.RequestVideoInfo(videoId)
                val response = withContext(Dispatchers.IO) {
                    downloader.getVideoInfo(request)
                }

                val details = response.details()
                val formats = response.videoFormats().map { format ->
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
                    videoId = videoId,
                    title = details.title(),
                    author = details.author(),
                    thumbnailUrl = details.thumbnails().firstOrNull()?.let {
                        if (it.contains("http")) it else "https://img.youtube.com/vi/$videoId/maxresdefault.jpg"
                    } ?: "https://img.youtube.com/vi/$videoId/maxresdefault.jpg",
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
                val videoId = info.videoId
                val request = com.github.kiulian.downloader.downloader.request.RequestVideoInfo(videoId)
                val response = withContext(Dispatchers.IO) {
                    downloader.getVideoInfo(request)
                }

                val format = response.videoFormats().find { it.itag().id().toString() == quality }
                if (format != null) {
                    val ext = format.format().extension().value()
                    val fileName = "${sanitizeFileName(info.title)}.$ext"
                    val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val outputFile = File(downloadsDir, fileName)

                    withContext(Dispatchers.IO) {
                        downloadFile(format.url(), outputFile)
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

    private fun downloadFile(urlStr: String, outputFile: File) {
        val url = URL(urlStr)
        val connection = url.openConnection() as HttpURLConnection
        connection.connectTimeout = 15000
        connection.readTimeout = 30000
        connection.connect()

        connection.inputStream.use { input ->
            FileOutputStream(outputFile).use { output ->
                val buffer = ByteArray(8192)
                var bytesRead: Int
                while (input.read(buffer).also { bytesRead = it } != -1) {
                    output.write(buffer, 0, bytesRead)
                }
            }
        }
        connection.disconnect()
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

    private fun extractVideoId(url: String): String? {
        val patterns = listOf(
            Regex("""(?:youtube\.com/watch\?v=|youtu\.be/|youtube\.com/embed/|youtube\.com/v/|youtube\.com/shorts/)([a-zA-Z0-9_-]{11})"""),
            Regex("""^([a-zA-Z0-9_-]{11})$""")
        )
        for (pattern in patterns) {
            val match = pattern.find(url)
            if (match != null) return match.groupValues[1]
        }
        return null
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
