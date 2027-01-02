package app.mediacollector.android.ui

import app.mediacollector.android.engine.preferredQuality
import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mediacollector.android.CollectorApp
import app.mediacollector.android.data.MediaItem
import app.mediacollector.android.data.Settings
import app.mediacollector.android.download.DownloadService
import app.mediacollector.android.engine.MediaInfo
import app.mediacollector.android.engine.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI

private val Context.uiPreferences by preferencesDataStore("appearance")
private val audioMode = booleanPreferencesKey("audio_mode")

data class LocalVideo(val uri: Uri, val name: String)

data class HomeState(
    val input: String = "", val info: MediaInfo? = null, val cover: String = "", val parsing: Boolean = false,
    val adding: Boolean = false, val audio: Boolean = false, val height: Int = 0,
    val format: String = "mp3", val collection: Boolean = false, val error: String = "", val localVideo: LocalVideo? = null,
    val groupId: String? = null
)

data class Environment(val extractor: String = "", val ffmpeg: String = "", val space: Long? = null, val checking: Boolean = false)

class CollectorViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as CollectorApp
    private val repo = app.downloads
    private val dao = repo.dao
    private val _home = MutableStateFlow(HomeState())
    val home = _home.asStateFlow()
    val settings = dao.settings().map { it ?: Settings() }.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val tasks = dao.tasks().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val media = dao.media().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val groups = dao.groups().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val environment = MutableStateFlow(Environment())
    private val messageChannel = Channel<String>(Channel.BUFFERED)
    val messages = messageChannel.receiveAsFlow()
    private val navigation = Channel<String>(Channel.CONFLATED)
    val routes = navigation.receiveAsFlow()
    private var inspectJob: Job? = null
    private var modeChanged = false

    init {
        viewModelScope.launch {
            app.restored.await()
            val mode = app.uiPreferences.data.first()[audioMode] ?: false
            if (!modeChanged) _home.update { it.copy(audio = mode, format = settings.value.audioFormat) }
        }
    }

    fun accountChanged() {
        if (_home.value.info?.platform == "Bilibili" || _home.value.parsing) input(_home.value.input)
    }

    fun receive(text: String) { input(text); navigation.trySend("home") }

    fun tasksRequested() { navigation.trySend("tasks") }

    fun input(value: String) {
        inspectJob?.cancel()
        _home.update { it.copy(input = value.take(4096), info = null, cover = "", parsing = false,
            collection = false, error = "", localVideo = null) }
    }

    fun localVideo(uri: Uri) {
        input("")
        inspectJob = viewModelScope.launch {
            try {
                val name = app.storage.videoName(uri)
                _home.update { it.copy(localVideo = LocalVideo(uri, name)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _home.update { it.copy(error = "无法读取所选视频，请重新选择。") }
            }
        }
    }

    fun mode(audio: Boolean) {
        modeChanged = true
        _home.update { it.copy(audio = audio, format = settings.value.audioFormat) }
        perform { app.uiPreferences.edit { it[audioMode] = audio } }
    }

    fun chooseHeight(value: Int) { _home.update { it.copy(height = value) } }
    fun chooseFormat(value: String) { _home.update { it.copy(format = value) } }
    fun chooseCollection(value: Boolean) { _home.update { it.copy(collection = value) } }
    fun chooseGroup(groupId: String?) { _home.update { it.copy(groupId = groupId) } }

    fun inspect() {
        val value = _home.value.input
        inspectJob?.cancel()
        _home.update { it.copy(parsing = true, info = null, cover = "", error = "") }
        inspectJob = viewModelScope.launch {
            try {
                val proxy = settings.value.proxy
                val info = app.engine.inspect(value, proxy)
                val height = preferredQuality(settings.value.height, info.heights)
                _home.update { it.copy(info = info, parsing = false, height = height, format = settings.value.audioFormat) }
                val image = app.storage.preview(info, proxy)
                _home.update { if (it.info == info) it.copy(cover = image) else it }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                _home.update { it.copy(parsing = false, error = friendlyError(failure)) }
            } catch (_: LinkageError) {
                _home.update { it.copy(parsing = false, error = "手机无法加载本地解析组件。") }
            }
        }
    }

    fun enqueue() {
        val selection = _home.value
        if (selection.adding || (selection.info == null && selection.localVideo == null)) return
        _home.update { it.copy(adding = true) }
        perform {
            try {
                val output = if (selection.audio) selection.format else "mp4"
                val local = selection.localVideo
                if (local != null) repo.queueLocal(local.uri, local.name, output, settings.value, selection.groupId)
                else repo.queue(checkNotNull(selection.info), output, selection.height, selection.collection,
                    settings.value, selection.cover, selection.groupId)
                navigation.trySend("tasks")
                DownloadService.start(app)
            } finally {
                _home.update { it.copy(adding = false) }
            }
        }
    }

    fun resumeQueued() = perform {
        if (dao.waiting(1).isNotEmpty()) DownloadService.start(app)
    }

    fun cancel(id: String) = perform { repo.cancel(id) }

    fun retry(id: String) = perform {
        if (dao.retry(id) == 1) DownloadService.start(app)
        else messageChannel.send("任务正在结束，请稍后重试。")
    }

    fun deleteTask(id: String) = perform { repo.deleteTask(id) }
    fun deleteMedia(item: MediaItem) = perform { repo.deleteMedia(item) }

    fun createGroup(name: String) = perform {
        repo.createGroup(name)
        messageChannel.send("已创建分组")
    }

    fun renameGroup(id: String, name: String) = perform {
        repo.renameGroup(id, name)
        messageChannel.send("已更新分组名称")
    }

    fun deleteGroup(id: String) = perform {
        if (repo.deleteGroup(id)) {
            _home.update { if (it.groupId == id) it.copy(groupId = null) else it }
            messageChannel.send("已删除分组，其中的任务和媒体已改为未分组")
        } else messageChannel.send("分组不存在，可能已被删除。")
    }

    fun moveTasks(ids: Set<String>, groupId: String?) = perform {
        if (ids.isEmpty()) return@perform
        val updated = repo.moveTasks(ids, groupId)
        messageChannel.send("已移动 $updated 条任务到「${groupName(groups.value, groupId)}」")
    }

    fun moveMedia(ids: Set<String>, groupId: String?) = perform {
        if (ids.isEmpty()) return@perform
        val updated = repo.moveMedia(ids, groupId)
        messageChannel.send("已移动 $updated 条媒体到「${groupName(groups.value, groupId)}」")
    }

    fun editMedia(item: MediaItem, title: String, author: String, groupId: String?) = perform {
        if (repo.editMedia(item, title, author, groupId)) messageChannel.send("已保存媒体资料")
        else messageChannel.send("媒体记录不存在，可能已被删除。")
    }

    fun deleteTasks(ids: Set<String>) = perform {
        if (ids.isEmpty()) return@perform
        var deleted = 0
        var failed = 0
        var firstError = ""
        for (id in ids) {
            try {
                if (repo.deleteTask(id)) deleted++ else failed++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed++
                if (firstError.isEmpty()) firstError = friendlyError(failure)
            }
        }
        messageChannel.send(when {
            failed == 0 -> "已删除 $deleted 条任务记录"
            deleted == 0 -> "删除失败：$firstError"
            else -> "已删除 $deleted 条，$failed 条未能删除：$firstError"
        })
    }

    fun deleteMedia(items: List<MediaItem>) = perform {
        if (items.isEmpty()) return@perform
        var deleted = 0
        var failed = 0
        var firstError = ""
        for (item in items) {
            try {
                if (repo.deleteMedia(item)) deleted++ else failed++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                failed++
                if (firstError.isEmpty()) firstError = friendlyError(failure)
            }
        }
        messageChannel.send(when {
            failed == 0 -> "已删除 $deleted 条媒体"
            deleted == 0 -> "删除失败：$firstError"
            else -> "已删除 $deleted 条，$failed 条未能删除：$firstError"
        })
    }

    fun saveSettings(value: Settings) = perform {
        val proxy = value.proxy.trim()
        if (proxy.isNotBlank()) {
            val parsed = runCatching { URI(proxy) }.getOrNull()
            require(parsed?.host != null && parsed.scheme in setOf("http", "socks5") && parsed.port in 1..65535 &&
                parsed.userInfo == null && parsed.path.isNullOrEmpty() && parsed.query == null && parsed.fragment == null) {
                "请输入 http://主机:端口 或 socks5://主机:端口。"
            }
        }
        dao.save(value.copy(proxy = proxy, concurrency = value.concurrency.coerceIn(1, 4)))
        messageChannel.send("设置已保存")
    }

    fun directory(uri: Uri?) = perform {
        if (uri != null) app.storage.rememberTree(uri)
        val current = dao.preferences() ?: Settings()
        dao.save(current.copy(tree = uri?.toString().orEmpty()))
        messageChannel.send("保存位置已更新")
    }

    fun directoryLabel(tree: String): String = app.storage.treeLabel(tree)

    fun settingsOpened() {
        // Avoid launching Python and FFprobe on each swipe back to Settings.
        if (environment.value.extractor.isBlank()) refreshEnvironment()
        else viewModelScope.launch {
            val space = runCatching { app.storage.freeSpace() }.getOrNull()
            environment.update { it.copy(space = space) }
        }
    }

    fun refreshEnvironment() {
        if (environment.value.checking) return
        environment.value = environment.value.copy(checking = true)
        viewModelScope.launch {
            val extractor = runCatching { app.engine.version() }.getOrDefault("不可用")
            val ffmpeg = runCatching { app.engine.ffmpegVersion() }.getOrDefault("不可用")
            environment.value = Environment(extractor, ffmpeg, runCatching { app.storage.freeSpace() }.getOrNull())
        }
    }

    fun notifyUser(text: String) { messageChannel.trySend(text) }

    private fun perform(action: suspend () -> Unit) = viewModelScope.launch {
        try {
            app.restored.await()
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            messageChannel.send(friendlyError(failure))
        }
    }
}
