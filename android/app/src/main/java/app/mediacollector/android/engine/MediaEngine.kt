package app.mediacollector.android.engine

import android.content.Context
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import com.yausername.youtubedl_android.YoutubeDLResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class Stream(
    val id: String, val height: Int, val video: String, val audio: String,
    val ext: String, val rate: Double, val bytes: Long, val fps: Double = 0.0, val tier: Int = height, val option: Int = tier
) {
    val hasVideo get() = video.isNotBlank() && video != "none"
    val hasAudio get() = audio.isNotBlank() && audio != "none"
}

data class MediaInfo(
    val url: String, val id: String, val title: String, val author: String,
    val platform: String, val thumbnail: String, val duration: Long,
    val streams: List<Stream>, val collection: Boolean, val requestUrl: String, val access: String = ""
) {
    val videoStreams get() = streams.filter { stream ->
        stream.hasVideo && (platform != "Bilibili" || (stream.ext == "mp4" &&
            listOf("avc", "hev1", "hvc1", "av01").any { stream.video.startsWith(it) }))
    }
    val heights get() = videoStreams.filter { it.tier > 0 }
        .sortedWith(compareByDescending<Stream> { it.tier }.thenBy { it.option })
        .map { it.option }.distinct()
    val audio get() = streams.filter { it.hasAudio }.maxByOrNull { it.rate }
}

data class Transfer(val fraction: Float?, val speed: Long?, val eta: Long?, val bytes: Long?)

class MediaEngine(private val context: Context) {
    private val runtime = YoutubeDL.getInstance()

    fun address(text: String): String {
        val value = VideoLinks.resolve(text)
            ?: error("请输入视频分享链接、BV号或AV号。")
        val url = runCatching { URI(value) }.getOrNull()
        require(url?.host != null && url.userInfo == null && value.length <= 4096) { "请输入视频分享链接、BV号或AV号。" }
        return value
    }

    private fun request(url: String? = null, proxy: String = ""): YoutubeDLRequest {
        val args = if (url == null) YoutubeDLRequest(emptyList()) else YoutubeDLRequest(address(url))
        args.addOption("--ignore-config").addOption("--no-plugin-dirs").addOption("--no-colors")
            .addOption("--socket-timeout", 15).addOption("--retries", 2).addOption("--fragment-retries", 2)
            .addOption("--extractor-retries", 1)
        if (proxy.isNotBlank()) args.addOption("--proxy", proxy)
        return args
    }

    private fun execute(url: String, args: YoutubeDLRequest) =
        Bili.execute(context, url, args) { runtime.execute(it) }

    suspend fun version(): String = runInterruptible(Dispatchers.IO) {
        runtime.init(context)
        val result = runtime.execute(request().addOption("--version"))
        requireSuccess(result, "无法读取下载引擎版本。")
        result.out.trim().ifBlank { error("无法读取下载引擎版本。") }
    }

    suspend fun ffmpegVersion(): String = withContext(Dispatchers.IO) {
        val probe = FFprobeKit.executeWithArguments(arrayOf("-version"))
        check(ReturnCode.isSuccess(probe.returnCode)) { "FFprobe 不可用。" }
        FFmpegKitConfig.getFFmpegVersion()
    }

    suspend fun inspect(input: String, proxy: String = ""): MediaInfo = try {
        withTimeout(50_000) {
            runInterruptible(Dispatchers.IO) {
                runtime.init(context)
                val url = address(input)
                val result = execute(url, request(url, proxy).addOption("--no-playlist")
                    .addOption("--playlist-items", "1").addOption("--dump-single-json"))
                requireSuccess(result, "无法解析这个链接。")
                val info = JSONObject(result.out)
                val entries = info.optJSONArray("entries")
                if (entries == null) mediaInfo(info, url)
                else {
                    val first = entries.optJSONObject(0) ?: error("合集没有可访问的条目。")
                    val parsed = if (first.has("formats")) mediaInfo(first, url) else {
                        // Flat playlist entries only carry a URL. Fetch the
                        // first playable item so the preview has real formats.
                        val itemUrl = first.text("webpage_url").ifBlank { first.text("url") }
                        check(itemUrl.startsWith("http")) { "合集条目没有可访问的链接。" }
                        val itemResult = execute(itemUrl, request(itemUrl, proxy).addOption("--no-playlist")
                            .addOption("--dump-single-json"))
                        requireSuccess(itemResult, "无法解析合集条目。")
                        mediaInfo(JSONObject(itemResult.out), itemUrl)
                    }
                    val count = maxOf(entries.length(), info.optInt("n_entries", 0), info.optInt("playlist_count", 0))
                    parsed.copy(collection = count > 1)
                }
            }
        }
    } catch (_: TimeoutCancellationException) {
        error("解析超时，请检查网络或代理后重试。")
    }

    suspend fun playlist(input: String, proxy: String): List<String> = try {
        withTimeout(60_000) {
            runInterruptible(Dispatchers.IO) {
                runtime.init(context)
                val result = execute(input, request(input, proxy).addOption("--yes-playlist")
                    .addOption("--flat-playlist").addOption("--dump-single-json"))
                requireSuccess(result, "无法读取合集。")
                val entries = JSONObject(result.out).optJSONArray("entries") ?: error("这个链接没有可识别的合集。")
                (0 until entries.length()).mapNotNull { index ->
                    val item = entries.optJSONObject(index) ?: return@mapNotNull null
                    val itemUrl = item.text("webpage_url").ifBlank { item.text("url") }
                    if (itemUrl.startsWith("http")) itemUrl else if (itemUrl.matches(Regex("[A-Za-z0-9_-]{11}")))
                        "https://www.youtube.com/watch?v=$itemUrl" else null
                }.distinct().ifEmpty { error("合集没有可解析的公开条目。") }
            }
        }
    } catch (_: TimeoutCancellationException) {
        error("读取合集超时，请检查网络后重试。")
    }

    suspend fun transfer(
        info: MediaInfo, stream: Stream, target: File, proxy: String, rateLimitBytes: Long, onProgress: (Transfer) -> Unit
    ): File = runInterruptible(Dispatchers.IO) {
        runtime.init(context)
        require(stream.id.matches(Regex("[A-Za-z0-9_.-]+"))) { "网站返回了无法识别的媒体格式。" }
        require(target.extension.matches(Regex("[a-z0-9]+")))
        val args = request(info.url, proxy).addOption("--no-playlist").addOption("--no-simulate")
            .addOption("--newline").addOption("--progress").addOption("--progress-delta", 0.5)
            .addOption("--progress-template", "download:mc:%(progress.downloaded_bytes)s:%(progress.total_bytes,progress.total_bytes_estimate)s:%(progress.speed)s:%(progress.eta)s")
            .addOption("--no-overwrites").addOption("--continue").addOption("-f", stream.id)
            .addOption("-o", target.absolutePath)
        if (rateLimitBytes > 0) args.addOption("--limit-rate", rateLimitBytes.toString())
        val processId = UUID.randomUUID().toString()
        try {
            val result = Bili.execute(context, info.url, args) { command ->
                runtime.execute(command, processId) { _, _, line ->
                    if (line.startsWith("mc:")) {
                        val fields = line.split(':')
                        val read = fields.getOrNull(1)?.toDoubleOrNull()?.toLong()
                        val total = fields.getOrNull(2)?.toDoubleOrNull()?.toLong()?.takeIf { it > 0 }
                        onProgress(Transfer(if (read != null && total != null) (read.toFloat() / total).coerceIn(0f, 1f) else null,
                            fields.getOrNull(3)?.toDoubleOrNull()?.toLong(), fields.getOrNull(4)?.toDoubleOrNull()?.toLong(), total))
                    }
                }
            }
            requireSuccess(result, "下载失败。")
            check(target.isFile && target.length() > 0) { "下载结束后没有找到媒体文件。" }
            target
        } finally {
            runtime.destroyProcessById(processId)
        }
    }

    suspend fun convertAudio(source: File, result: File, media: MediaInfo, quality: String, cover: File?, localMp4: Boolean = false) {
        val mp3 = result.extension == "mp3"
        val inputs = (if (localMp4) localInput else emptyList()) + listOf("-i", source.path) +
            if (cover != null) listOf("-i", cover.path) else emptyList()
        val attached = if (cover != null) listOf("-map", "1:v:0", "-c:v", "mjpeg", "-disposition:v:0", "attached_pic") else emptyList()
        val tags = if (mp3) listOf("-id3v2_version", "3") else emptyList()
        val encoding = when {
            !mp3 -> listOf("-c:a", "flac")
            quality == "320" -> listOf("-c:a", "libmp3lame", "-b:a", "320k")
            else -> listOf("-c:a", "libmp3lame", "-q:a", "0")
        }
        convert(inputs + listOf("-map", "0:a:0", "-map_metadata", "-1") + encoding + attached + tags +
            listOf("-metadata", "title=${media.title}", "-metadata", "artist=${media.author}",
                "-metadata", "comment=${media.url}", result.path))
    }

    suspend fun mergeVideo(video: File, audio: File?, result: File, audioCodec: String = "") {
        val inputs = listOf("-i", video.path) + if (audio != null) listOf("-i", audio.path) else emptyList()
        val mapping = listOf("-map", "0:v:0", "-map", if (audio != null) "1:a:0" else "0:a:0?")
        val encodedAudio = if (audioCodec.startsWith("mp4a")) listOf("-c:a", "copy")
            else listOf("-c:a", "aac", "-b:a", "192k")
        convert(inputs + mapping + listOf("-c:v", "copy") + encodedAudio + listOf("-movflags", "+faststart", result.path))
    }

    suspend fun probe(file: File, localMp4: Boolean = false): JSONObject = withContext(Dispatchers.IO) {
        val options = if (localMp4) localInput else emptyList()
        val command = listOf("-v", "error", "-show_format", "-show_streams", "-of", "json") + options + file.path
        val session = FFprobeKit.executeWithArguments(command.toTypedArray())
        check(ReturnCode.isSuccess(session.returnCode)) { "无法读取生成文件的媒体信息。" }
        JSONObject(session.output)
    }

    private suspend fun convert(arguments: List<String>) = suspendCancellableCoroutine { continuation ->
        val session = FFmpegKit.executeWithArgumentsAsync((listOf("-hide_banner", "-loglevel", "error", "-y") + arguments).toTypedArray()) {
            if (ReturnCode.isSuccess(it.returnCode)) continuation.resume(Unit)
            else continuation.resumeWithException(IllegalStateException("媒体合并或转码失败。"))
        }
        continuation.invokeOnCancellation { FFmpegKit.cancel(session.sessionId) }
    }

    private fun mediaInfo(json: JSONObject, fallback: String): MediaInfo {
        val url = json.text("webpage_url").ifBlank { fallback }
        val name = json.text("extractor_key").lowercase()
        val platform = when {
            "bili" in name -> "Bilibili"
            "youtube" in name -> "YouTube"
            "douyin" in name -> "Douyin"
            else -> "Other"
        }
        val formats = json.optJSONArray("formats")
        val streams = (0 until (formats?.length() ?: 0)).mapNotNull { index ->
            val item = formats?.optJSONObject(index) ?: return@mapNotNull null
            val id = item.text("format_id")
            val ext = item.text("ext")
            if (!id.matches(Regex("[A-Za-z0-9_.-]+")) || !ext.matches(Regex("[a-z0-9]+")) || item.optBoolean("has_drm")) return@mapNotNull null
            val video = item.text("vcodec")
            val audio = item.text("acodec")
            val height = item.optInt("height")
            val qn = if (platform == "Bilibili") item.optInt("quality") else 0
            val tier = if (platform == "Bilibili") biliTier(qn, item.optInt("width"), height) else height
            val stream = Stream(id, height, video, audio, ext,
                item.optDouble("abr", item.optDouble("tbr", 0.0)), item.optLong("filesize", item.optLong("filesize_approx")), item.optDouble("fps", 0.0), tier, qualityKey(qn, tier))
            stream.takeIf { it.hasVideo || it.hasAudio }
        }
        check(streams.isNotEmpty()) { "该资源没有可识别的公开音视频流。" }
        val collection = json.optInt("n_entries", 0) > 1 || json.optInt("playlist_count", 0) > 1
        val thumbnail = json.text("thumbnail").let { value ->
            val uri = runCatching { URI(value) }.getOrNull()
            if (uri?.scheme == "http" && uri.host?.endsWith(".hdslb.com") == true) value.replaceFirst("http:", "https:") else value
        }
        return MediaInfo(url, json.text("id"), json.text("title").ifBlank { "未命名媒体" },
            json.text("uploader").ifBlank { json.text("channel") }, platform, thumbnail,
            json.optLong("duration"), streams.distinctBy { it.id }, collection, fallback, if (platform == "Bilibili") Bili.access(url) else "")
    }

    private fun requireSuccess(result: YoutubeDLResponse, fallback: String) {
        val warning = result.err.lowercase()
        if ("only preview format" in warning || "only the preview" in warning || "仅供试看" in warning) error("当前仅有试看，请检查大会员或充电权限。")
        if (result.exitCode != 0) {
            if ("supporter-only" in warning) error("充电专属，请检查账号与充电档位。")
            if ("premium members only" in warning) error("大会员专享，请检查账号和会员有效期。")
            val detail = (result.err + "\n" + result.out).lineSequence()
                .map { it.trim() }.lastOrNull { it.isNotBlank() }
            error(detail?.takeIf { it.length <= 500 } ?: fallback)
        }
    }
}

private val localInput = listOf("-protocol_whitelist", "file,pipe", "-f", "mov")

private fun JSONObject.text(key: String): String = if (isNull(key)) "" else optString(key)

fun friendlyError(error: Throwable): String {
    val text = error.message.orEmpty()
    val lower = text.lowercase()
    return when {
        "[douyin]" in lower && ("http error 403" in lower || "fresh cookies" in lower) ->
            "抖音拒绝了链接解析。若作品允许保存，请在抖音保存后选择本地视频。"
        "drm" in lower -> "该资源受 DRM 保护。"
        "sign in" in lower || "login" in lower || "private video" in lower || "confirm you" in lower || "members-only" in lower ->
            "来源网站要求登录、会员资格或真人验证，当前无法访问。"
        "timed out" in lower || "timeout" in lower -> "连接来源网站超时，请检查网络或代理后重试。"
        "http error 429" in lower || "http error 412" in lower -> "来源网站限制请求，请稍后再试。"
        "http error 404" in lower -> "来源返回 404，请确认链接仍能访问。"
        "no space left" in lower -> "可用存储空间不足。"
        "getaddrinfo" in lower || "no address associated" in lower || "name or service not known" in lower || "name resolution" in lower ->
            "无法解析网站域名，请检查手机网络、DNS 或代理。"
        "certificate" in lower || "connection" in lower || "network" in lower || "unable to download" in lower ->
            "无法连接来源网站或媒体流，请检查网络或代理。"
        "http error 403" in lower -> "来源网站拒绝访问这个资源。"
        text.any { it in '\u4e00'..'\u9fff' } -> text.take(280)
        else -> "无法处理这个资源，请检查链接或稍后重试。"
    }
}
