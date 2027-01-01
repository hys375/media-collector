package app.mediacollector.android.download

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import app.mediacollector.android.data.CollectorDatabase
import app.mediacollector.android.data.DownloadTask
import app.mediacollector.android.data.MediaGroup
import app.mediacollector.android.data.MediaItem
import app.mediacollector.android.data.Settings
import app.mediacollector.android.data.Stage
import app.mediacollector.android.engine.MediaEngine
import app.mediacollector.android.engine.MediaInfo
import app.mediacollector.android.engine.Stream
import app.mediacollector.android.engine.Transfer
import app.mediacollector.android.engine.friendlyError
import app.mediacollector.android.storage.MediaStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class DownloadRepository(
    private val context: Context, private val db: CollectorDatabase,
    private val engine: MediaEngine, private val storage: MediaStorage
) {
    val dao = db.dao()
    private val running = ConcurrentHashMap.newKeySet<String>()
    private fun runningKey(id: String, attempt: Int) = "$id#$attempt"

    suspend fun restore() = withContext(Dispatchers.IO) {
        for (directory in File(context.filesDir, "jobs").listFiles().orEmpty()) {
            if (File(directory, LOCAL_SOURCE).isFile && dao.task(directory.name) == null) directory.deleteRecursively()
        }
        for (task in dao.pendingFiles()) {
            runCatching { storage.remove(Uri.parse(task.pendingUri)) }
            dao.pending(task.id, task.attempt, "")
        }
        dao.interrupt(System.currentTimeMillis())
    }

    suspend fun queue(info: MediaInfo, output: String, height: Int, collection: Boolean, settings: Settings, coverPath: String,
                      groupId: String? = null) {
        val urls = if (collection) engine.playlist(info.requestUrl, settings.proxy) else listOf(info.url)
        dao.enqueue(urls.map { url ->
            val current = url == info.url
            DownloadTask(UUID.randomUUID().toString(), url, output, height, settings.mp3Quality, settings.tree,
                title = if (current) info.title else "等待解析合集条目", author = if (current) info.author else "",
                videoId = if (current) info.id else "", platform = info.platform, coverPath = if (current) coverPath else "",
                groupId = groupId)
        })
    }

    suspend fun queueLocal(uri: Uri, name: String, output: String, settings: Settings,
                           groupId: String? = null) = withContext(Dispatchers.IO) {
        require(output in setOf("mp4", "mp3", "flac"))
        val id = UUID.randomUUID().toString()
        val directory = storage.work(id)
        check(directory.mkdirs()) { "无法创建本地视频临时目录。" }
        try {
            storage.copyVideo(uri, File(directory, LOCAL_SOURCE))
            dao.enqueue(listOf(DownloadTask(id, "local:$id", output, 0, settings.mp3Quality, settings.tree,
                title = name.substringBeforeLast('.').ifBlank { "本地视频" }, platform = "本地视频", groupId = groupId)))
        } catch (failure: Exception) {
            withContext(NonCancellable) {
                if (dao.task(id) == null) directory.deleteRecursively()
            }
            throw failure
        }
    }

    suspend fun cancel(id: String) {
        val task = dao.task(id) ?: return
        dao.stop(id, task.attempt, Stage.cancelled.name, "", System.currentTimeMillis())
    }

    suspend fun deleteTask(id: String): Boolean = withContext(Dispatchers.IO) {
        check(running.none { it.startsWith("$id#") }) { "任务正在结束，请稍后删除。" }
        val task = dao.task(id)
        val deleted = dao.deleteTask(id) == 1
        if (deleted) {
            storage.work(id).deleteRecursively()
            if (task?.state != Stage.completed) File(context.filesDir, "covers/$id.jpg").delete()
        }
        deleted
    }

    suspend fun deleteMedia(item: MediaItem): Boolean = withContext(Dispatchers.IO) {
        val uri = Uri.parse(item.uri)
        val removed = try {
            storage.remove(uri)
        } catch (_: java.io.FileNotFoundException) {
            // An already removed file has no remaining data to delete.
            true
        }
        check(removed) { "无法删除设备中的文件，媒体记录已保留。" }
        dao.deleteMedia(item.id)
        if (item.coverPath.isNotBlank()) File(item.coverPath).delete()
        true
    }

    private fun cleanGroupName(raw: String): String {
        val name = raw.trim()
        require(name.isNotEmpty()) { "分组名称不能为空。" }
        require(name.length <= 40) { "分组名称不能超过 40 个字符。" }
        return name
    }

    private suspend fun requireGroup(groupId: String?) {
        if (groupId != null) check(dao.group(groupId) != null) { "分组不存在，可能已被删除。" }
    }

    suspend fun createGroup(name: String): String = withContext(Dispatchers.IO) {
        val clean = cleanGroupName(name)
        check(dao.duplicateGroup(clean, "") == null) { "分组名称已存在。" }
        val id = UUID.randomUUID().toString()
        dao.insertGroup(MediaGroup(id, clean))
        id
    }

    suspend fun renameGroup(id: String, name: String) = withContext(Dispatchers.IO) {
        val clean = cleanGroupName(name)
        check(dao.group(id) != null) { "分组不存在，可能已被删除。" }
        check(dao.duplicateGroup(clean, id) == null) { "分组名称已存在。" }
        dao.renameGroup(id, clean)
    }

    suspend fun deleteGroup(id: String): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            val deleted = dao.deleteGroup(id) > 0
            dao.clearTaskGroup(id)
            dao.clearMediaGroup(id)
            deleted
        }
    }

    suspend fun moveTasks(ids: Set<String>, groupId: String?): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        requireGroup(groupId)
        db.withTransaction { ids.sumOf { dao.setTaskGroup(it, groupId) } }
    }

    suspend fun moveMedia(ids: Set<String>, groupId: String?): Int = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext 0
        requireGroup(groupId)
        db.withTransaction { ids.sumOf { dao.setMediaGroup(it, groupId) } }
    }

    suspend fun editMedia(item: MediaItem, title: String, author: String, groupId: String?): Boolean =
        withContext(Dispatchers.IO) {
            val cleanTitle = title.trim()
            val cleanAuthor = author.trim()
            require(cleanTitle.isNotEmpty()) { "媒体标题不能为空。" }
            require(cleanTitle.length <= 200) { "媒体标题不能超过 200 个字符。" }
            require(cleanAuthor.length <= 200) { "创作者不能超过 200 个字符。" }
            requireGroup(groupId)
            dao.editMedia(item.id, cleanTitle, cleanAuthor, groupId) > 0
        }

    suspend fun execute(task: DownloadTask) = withContext(Dispatchers.IO) {
        val key = runningKey(task.id, task.attempt)
        if (!running.add(key)) return@withContext
        val directory = storage.work(task.id)
        try {
            if (dao.claim(task.id, task.attempt) == 0) return@withContext
            if (task.url == "local:${task.id}") {
                processLocal(task, directory)
                directory.deleteRecursively()
                return@withContext
            }
            val prefs = dao.preferences() ?: Settings()
            val proxy = prefs.proxy
            check(directory.isDirectory || directory.mkdirs()) { "无法创建下载临时目录。" }
            val media = engine.inspect(task.url, proxy)
            val image = storage.cover(media.thumbnail, directory, proxy)
            val cover = image?.let {
                val folder = File(context.filesDir, "covers").apply { mkdirs() }
                it.copyTo(File(folder, "${task.id}.jpg"), overwrite = true)
            }
            if (dao.identify(task.id, task.attempt, media.title, media.author, media.id, media.platform, cover?.path.orEmpty()) == 0)
                throw CancellationException()
            val output = File(directory, "result.${task.output}")
            if (task.audio) {
                val stream = media.streams.filter { it.hasAudio && !it.hasVideo }.maxByOrNull { it.rate }
                    ?: media.audio ?: error("该资源没有可访问的音轨。")
                val audio = transfer(task.id, task.attempt, media, stream, directory, "audio", prefs, 0f, 0.92f)
                progress(task.id, task.attempt, Stage.processing, 0.94f)
                engine.convertAudio(audio, output, media, task.mp3Quality, cover)
            } else {
                val bili = media.platform == "Bilibili"
                val videos = if (bili) media.videoStreams else media.videoStreams.filter {
                    it.ext == "mp4" && it.video.startsWith("avc")
                }
                val choices = if (task.height == 0) videos else videos.filter { it.option == task.height }
                    .ifEmpty { videos.filter { it.option > 0 && it.height == task.height } } // Previously queued pixel heights
                val stream = (if (bili) choices.maxWithOrNull(compareBy<Stream>({ it.tier }, { it.fps }, { it.rate }))
                    else choices.maxByOrNull { it.rate }) ?: error("所选清晰度没有可用的 MP4 视频，请重新选择。")
                val audioStream = if (stream.hasAudio) null else media.streams.filter { it.hasAudio && !it.hasVideo }
                    .maxWithOrNull(compareBy<Stream>({ it.audio.startsWith("mp4a") }, { it.rate }))
                val first = if (audioStream == null) 0.92f else 0.69f
                val video = transfer(task.id, task.attempt, media, stream, directory, "video", prefs, 0f, first)
                val audio = audioStream?.let { transfer(task.id, task.attempt, media, it, directory, "audio", prefs, first, 0.92f) }
                progress(task.id, task.attempt, Stage.processing, 0.94f)
                engine.mergeVideo(video, audio, output, (audioStream ?: stream).audio)
            }
            val streams = engine.probe(output).optJSONArray("streams") ?: error("生成文件没有可识别的媒体流。")
            publish(task, output, media, cover, streams)
            directory.deleteRecursively()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                dao.stop(task.id, task.attempt, Stage.interrupted.name, "下载已中断，可以重试。", System.currentTimeMillis())
            }
            throw cancelled
        } catch (failure: Exception) {
            dao.stop(task.id, task.attempt, Stage.failed.name, friendlyError(failure), System.currentTimeMillis())
        } catch (_: LinkageError) {
            dao.stop(task.id, task.attempt, Stage.failed.name, "手机无法加载原生媒体处理组件。", System.currentTimeMillis())
        } finally {
            running.remove(key)
        }
    }

    private suspend fun processLocal(task: DownloadTask, directory: File) {
        progress(task.id, task.attempt, Stage.processing, null)
        val source = File(directory, LOCAL_SOURCE)
        check(source.isFile) { "本地源文件已丢失，请重新选择视频。" }
        val details = engine.probe(source, localMp4 = true)
        val originalStreams = details.optJSONArray("streams") ?: error("本地文件没有可用的视频流。")
        val streamTypes = (0 until originalStreams.length()).map { originalStreams.optJSONObject(it)?.optString("codec_type") }
        check("video" in streamTypes) { "请选择有效的 MP4 视频。" }
        val duration = details.optJSONObject("format")?.optDouble("duration", 0.0)?.toLong() ?: 0L
        val media = MediaInfo(task.url, "", task.title, "", task.platform, "", duration, emptyList(), false, task.url)
        if (task.audio) {
            check("audio" in streamTypes) { "所选视频没有音轨。" }
            val output = File(directory, "result.${task.output}")
            engine.convertAudio(source, output, media, task.mp3Quality, cover = null, localMp4 = true)
            val streams = engine.probe(output).optJSONArray("streams") ?: error("生成文件没有可识别的音轨。")
            publish(task, output, media, null, streams)
        } else {
            publish(task, source, media, null, originalStreams)
        }
    }

    private suspend fun transfer(id: String, attempt: Int, media: MediaInfo, stream: Stream, directory: File, name: String, prefs: Settings,
                                 from: Float, to: Float): File = coroutineScope {
        progress(id, attempt, Stage.downloading, from, bytes = stream.bytes.takeIf { it > 0 })
        val events = Channel<Transfer>(Channel.CONFLATED)
        val observer = launch {
            for (event in events) progress(id, attempt, Stage.downloading, event.fraction?.let { from + it * (to - from) }, event)
        }
        try {
            engine.transfer(media, stream, File(directory, "$name-${stream.id}.${stream.ext}"), prefs.proxy, prefs.rateLimitBytes) { events.trySend(it) }
        } finally {
            events.close()
            observer.join()
        }
    }

    private suspend fun progress(id: String, attempt: Int, stage: Stage, progress: Float?, event: Transfer? = null, bytes: Long? = event?.bytes) {
        if (dao.update(id, attempt, stage.name, progress, event?.speed, event?.eta, bytes) == 0) throw CancellationException()
    }

    private suspend fun publish(task: DownloadTask, output: File, media: MediaInfo, cover: File?, streams: JSONArray) {
        val caller = currentCoroutineContext()
        withContext(NonCancellable) {
            var uri: Uri? = null
            var written = false
            try {
                val groupId = dao.task(task.id)?.groupId ?: task.groupId
                val saved = storage.save(output, media, task.tree, onCreated = {
                    uri = it
                    if (dao.pending(task.id, task.attempt, it.toString()) == 0) throw CancellationException()
                }, stillWanted = { caller.ensureActive() })
                uri = Uri.parse(saved.uri)
                val now = System.currentTimeMillis()
                db.withTransaction {
                    if (dao.finish(task.id, task.attempt, saved.uri, saved.bytes, now) == 0) throw CancellationException()
                    dao.insertMedia(MediaItem(task.id, task.url, saved.uri, saved.name, saved.location, media.title, media.author,
                        media.platform, task.output, cover?.path.orEmpty(), saved.bytes, media.duration, streams.toString(), now, groupId))
                }
                written = true
            } finally {
                if (!written) {
                    uri?.let { runCatching { storage.remove(it) } }
                    dao.pending(task.id, task.attempt, "")
                }
            }
        }
    }

    private companion object {
        const val LOCAL_SOURCE = "local.mp4"
    }
}
