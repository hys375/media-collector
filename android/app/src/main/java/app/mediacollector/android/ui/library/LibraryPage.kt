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
import app.mediacollector.android.data.MediaGroup
import app.mediacollector.android.storage.MediaStorage
import app.mediacollector.android.ui.*
import org.json.JSONArray

@Composable
internal fun LibraryPage(items: List<MediaItem>, groups: List<MediaGroup>, model: CollectorViewModel, largeLayout: Boolean) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var platform by rememberSaveable { mutableStateOf("") }
    var mediaKind by rememberSaveable { mutableStateOf("") }
    var groupFilter by rememberSaveable { mutableStateOf("") }
    var newest by rememberSaveable { mutableStateOf(true) }
    var detail by remember { mutableStateOf<MediaItem?>(null) }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var deleting by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    var editingItem by remember { mutableStateOf<MediaItem?>(null) }
    var managingGroups by remember { mutableStateOf(false) }
    val platforms = remember(items) {
        listOf("" to "全部") + items.map { it.platform }.distinct().sorted().map { it to it }
    }
    val shown = remember(items, query, mediaKind, platform, groupFilter, newest) {
        val term = query.trim()
        val filtered = if (term.isEmpty() && mediaKind.isEmpty() && platform.isEmpty() && groupFilter.isEmpty()) items
        else items.filter { item ->
            (term.isEmpty() || item.title.contains(term, true)) &&
                (mediaKind.isEmpty() || (mediaKind == "audio") == item.audio) &&
                (platform.isEmpty() || item.platform == platform) &&
                when (groupFilter) {
                    "" -> true
                    UNGROUPED -> item.groupId == null
                    else -> item.groupId == groupFilter
                }
        }
        if (newest) filtered else filtered.asReversed()
    }
    val selectableIds = remember(shown, editing) {
        if (editing) shown.mapTo(mutableSetOf()) { it.id } else emptySet()
    }
    val allSelected = selectableIds.isNotEmpty() && selected.containsAll(selectableIds)

    LaunchedEffect(selectableIds, editing) {
        if (editing) selected = selected.intersect(selectableIds)
    }
    LaunchedEffect(groups) {
        if (groupFilter.isNotEmpty() && groupFilter != UNGROUPED && groups.none { it.id == groupFilter }) groupFilter = ""
    }
    fun toggle(id: String) {
        selected = if (id in selected) selected - id else selected + id
    }

    fun useFile(item: MediaItem, share: Boolean) {
        if (!openFile(context, item, share)) model.notifyUser("无法打开文件，请检查文件是否仍在或手机是否有可打开的应用。")
    }

    PageGrid(largeLayout) {
        fullWidthItem {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) {
                    Heading("媒体资料库")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ managingGroups = true }) { Text("管理分组") }
                    TextButton(
                        onClick = { editing = !editing; selected = emptySet() },
                        enabled = editing || items.isNotEmpty(),
                    ) { Text(if (editing) "完成" else "编辑") }
                }
            }
        }
        fullWidthItem {
            Panel {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("搜索标题") })
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    Choice("平台", platform, platforms,
                        { platform = it }, Modifier.weight(1f))
                    Choice("格式", mediaKind, listOf("" to "全部", "video" to "视频", "audio" to "音频"),
                        { mediaKind = it }, Modifier.weight(1f))
                    Choice("排序", newest, listOf(true to "最新", false to "最早"), { newest = it }, Modifier.weight(1f))
                }
                Choice("分组", groupFilter, listOf("" to "全部分组") + groupOptions(groups),
                    { groupFilter = it }, Modifier.fillMaxWidth())
            }
        }
        if (editing) fullWidthItem {
            SelectionBar(
                selectedCount = selected.size,
                allSelected = allSelected,
                canSelectAll = selectableIds.isNotEmpty(),
                onToggleAll = { selected = if (allSelected) emptySet() else selectableIds },
                onDelete = { deleting = shown.filter { it.id in selected } },
                hint = "可批量移动分组；删除会同时移除手机中的文件和对应资料库记录。",
            )
        }
        if (editing) fullWidthItem {
            GroupMovePanel(groups, selected.size) { target ->
                val ids = selected
                editing = false
                selected = emptySet()
                model.moveMedia(ids, target)
            }
        }
        if (shown.isEmpty()) fullWidthItem {
            if (items.isEmpty()) Empty("暂无媒体", "下载完成后，文件会自动出现在资料库。")
            else Empty("没有匹配文件", "请调整搜索词或筛选条件。")
        }
        items(shown, key = { it.id }, contentType = { "media" }) { item ->
            Panel {
                Row(Modifier.fillMaxWidth().clickable { if (editing) toggle(item.id) else detail = item }, horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (editing) {
                        Checkbox(
                            checked = item.id in selected,
                            onCheckedChange = { checked -> if (checked) selected = selected + item.id else selected = selected - item.id },
                        )
                    }
                    Cover(item.coverPath, if (item.audio) Modifier.size(68.dp) else Modifier.size(94.dp, 64.dp), thumbnail = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(item.author, item.platform, item.format.uppercase()).filter(String::isNotBlank).joinToString(" · "),
                            color = Secondary, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Row {
                            SmallLabel(groupName(groups, item.groupId))
                        }
                    }
                }
                if (!editing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton({ useFile(item, false) }) { Text("打开") }
                        TextButton({ useFile(item, true) }) { Text("分享") }
                        TextButton({ detail = item }) { Text("详情") }
                        TextButton({ editingItem = item }) { Text("编辑") }
                        TextButton({ deleting = listOf(item) }) { Text("删除") }
                    }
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
                    Text("分组\n${groupName(groups, item.groupId)}")
                    val streams = streamText(item.streams)
                    if (streams.isNotBlank()) Text(streams)
                    Text("来源\n${item.source}", color = Secondary)
                }
            }, confirmButton = { TextButton({ detail = null }) { Text("完成") } })
    }
    deleting.takeIf { it.isNotEmpty() }?.let { targets ->
        val count = targets.size
        AlertDialog(
            onDismissRequest = { deleting = emptyList() },
            title = { Text(if (count == 1) "删除手机中的文件？" else "删除选中的 $count 个文件？") },
            text = {
                Text(if (count == 1) targets.first().fileName else "将同时删除手机中的文件和对应资料库记录，且无法撤销。")
            },
            confirmButton = {
                TextButton({
                    val selectedTargets = targets
                    deleting = emptyList()
                    if (editing) {
                        editing = false
                        selected = emptySet()
                        model.deleteMedia(selectedTargets)
                    } else model.deleteMedia(selectedTargets.first())
                }) { Text("删除文件") }
            },
            dismissButton = { TextButton({ deleting = emptyList() }) { Text("取消") } },
        )
    }
    editingItem?.let { item ->
        MediaEditDialog(item, groups, model) { editingItem = null }
    }
    if (managingGroups) GroupManagerDialog(groups, model) { managingGroups = false }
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
