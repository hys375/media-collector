package app.mediacollector.android.ui.library

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.data.MediaItem
import app.mediacollector.android.storage.MediaStorage
import app.mediacollector.android.ui.*
import org.json.JSONArray

@Composable
internal fun LibraryPage(items: List<MediaItem>, model: CollectorViewModel, largeLayout: Boolean) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf("") }
    var platform by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf("") }
    var newest by rememberSaveable { mutableStateOf(true) }
    var detail by remember { mutableStateOf<MediaItem?>(null) }
    var delete by remember { mutableStateOf<MediaItem?>(null) }
    val types = listOf("" to "全部", "video" to "视频", "audio" to "音频")
    val shown = items.filter { item ->
        (query.isBlank() || item.title.contains(query.trim(), true)) &&
            (type.isEmpty() || (type == "audio") == item.audio) &&
            (platform == "" || item.platform == platform) && (format == "" || item.format == format)
    }.let { if (newest) it else it.asReversed() }

    fun useFile(item: MediaItem, share: Boolean) {
        if (!openFile(context, item, share)) model.notifyUser("无法打开文件，请检查文件是否仍在或手机是否有可打开的应用。")
    }

    PageGrid(largeLayout) {
        fullWidthItem { Heading("媒体资料库", "查看、播放或分享已经保存到设备的文件。") }
        fullWidthItem {
            Panel {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索标题") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    types.forEach { (key, value) -> FilterChip(type == key, { type = key }, { Text(value) }) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Choice("平台", platform, listOf("" to "全部") + items.map { it.platform }.distinct().sorted().map { it to it },
                        { platform = it }, Modifier.weight(1f))
                    Choice("格式", format, listOf("" to "全部", "mp4" to "MP4", "mp3" to "MP3", "flac" to "FLAC"),
                        { format = it }, Modifier.weight(1f))
                    Choice("排序", newest, listOf(true to "最新", false to "最早"), { newest = it }, Modifier.weight(1f))
                }
            }
        }
        if (shown.isEmpty()) fullWidthItem {
            if (items.isEmpty()) Empty("暂无媒体", "下载完成后，文件会自动出现在资料库。")
            else Empty("没有匹配文件", "请调整搜索词或筛选条件。")
        }
        items(shown, key = { it.id }) { item ->
            Panel {
                Row(Modifier.fillMaxWidth().clickable { detail = item }, horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Cover(item.coverPath, if (item.audio) Modifier.size(68.dp) else Modifier.size(94.dp, 64.dp), thumbnail = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(item.author, item.platform, item.format.uppercase()).filter(String::isNotBlank).joinToString(" · "),
                            color = Secondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ useFile(item, false) }) { Text("打开") }
                    TextButton({ useFile(item, true) }) { Text("分享") }
                    TextButton({ detail = item }) { Text("详情") }
                    TextButton({ delete = item }) { Text("删除") }
                }
            }
        }
    }
    detail?.let { item ->
        AlertDialog(onDismissRequest = { detail = null }, title = { Text("文件详情") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(item.title, fontWeight = FontWeight.SemiBold)
                    Text(item.fileName)
                    val labels = listOf(item.format.uppercase(), sizeText(item.bytes), item.duration.takeIf { it > 0 }?.let(::timeText).orEmpty())
                    Text(labels.filter(String::isNotBlank).joinToString(" · "), color = Secondary)
                    Text("保存位置\n${item.directory}")
                    Text("保存时间\n${dateText(item.created)}")
                    val streams = streamText(item.streams)
                    if (streams.isNotBlank()) Text(streams)
                    Text("来源\n${item.source}", color = Secondary)
                }
            }, confirmButton = { TextButton({ detail = null }) { Text("完成") } })
    }
    delete?.let { item ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("删除手机中的文件？") }, text = { Text(item.fileName) },
            confirmButton = { TextButton({ delete = null; model.deleteMedia(item) }) { Text("删除文件") } },
            dismissButton = { TextButton({ delete = null }) { Text("取消") } })
    }
}

private fun openFile(context: Context, item: MediaItem, share: Boolean): Boolean = runCatching {
    val uri = Uri.parse(item.uri)
    val mime = MediaStorage.mimeType(item.format)
    val launch = if (share) Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
    } else Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, mime) }
    launch.clipData = ClipData.newUri(context.contentResolver, item.fileName, uri)
    launch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(if (share) Intent.createChooser(launch, "分享媒体") else launch)
}.isSuccess

private fun streamText(encoded: String): String = runCatching {
    val entries = JSONArray(encoded)
    (0 until entries.length()).mapNotNull { index ->
        val stream = entries.getJSONObject(index)
        val codec = stream.optString("codec_name").uppercase()
        when (stream.optString("codec_type")) {
            "audio" -> "音轨 $codec · ${stream.optString("sample_rate")} Hz · ${stream.optInt("channels")} 声道"
            "video" -> if (stream.optJSONObject("disposition")?.optInt("attached_pic") == 1) "内嵌封面" else
                "画面 $codec · ${stream.optInt("width")} × ${stream.optInt("height")}"
            else -> null
        }
    }.joinToString("\n")
}.getOrDefault("")
