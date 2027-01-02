package app.mediacollector.android.ui.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.data.DownloadTask
import app.mediacollector.android.data.MediaGroup
import app.mediacollector.android.data.Stage
import app.mediacollector.android.ui.*

@Composable
internal fun TasksPage(tasks: List<DownloadTask>, groups: List<MediaGroup>, model: CollectorViewModel, largeLayout: Boolean) {
    var onlyActive by rememberSaveable { mutableStateOf(false) }
    var groupFilter by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var deleting by remember { mutableStateOf<List<DownloadTask>>(emptyList()) }
    var managingGroups by remember { mutableStateOf(false) }
    var pickingGroup by remember { mutableStateOf(false) }
    val visible = remember(tasks, groupFilter, onlyActive) {
        if (groupFilter.isEmpty() && !onlyActive) tasks else tasks.filter { task ->
            (!onlyActive || task.state.active) && when (groupFilter) {
                "" -> true
                UNGROUPED -> task.groupId == null
                else -> task.groupId == groupFilter
            }
        }
    }
    val selectableIds = remember(visible, editing) {
        if (editing) visible.asSequence().filterNot { it.state.active }.map { it.id }.toSet() else emptySet()
    }
    val allSelected = selectableIds.isNotEmpty() && selected.containsAll(selectableIds)

    LaunchedEffect(selectableIds, editing) {
        if (editing) selected = selected.intersect(selectableIds)
    }
    LaunchedEffect(groups) {
        if (groupFilter.isNotEmpty() && groupFilter != UNGROUPED && groups.none { it.id == groupFilter }) groupFilter = ""
    }
    fun toggle(id: String, checked: Boolean) {
        selected = if (checked) selected + id else selected - id
    }

    PageGrid(largeLayout) {
        fullWidthItem {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) {
                    Heading("下载任务")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({ managingGroups = true }) { Text("管理分组") }
                    TextButton(
                        onClick = { editing = !editing; selected = emptySet() },
                        enabled = editing || tasks.isNotEmpty(),
                    ) { Text(if (editing) "完成" else "编辑") }
                }
            }
        }
        fullWidthItem {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(!onlyActive, { onlyActive = false }, { Text("全部任务") })
                FilterChip(onlyActive, { onlyActive = true }, { Text("待处理") })
                Spacer(Modifier.weight(1f))
                OutlinedButton(
                    onClick = { pickingGroup = true },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                    modifier = Modifier.height(32.dp).widthIn(max = 112.dp),
                ) {
                    Text(
                        when (groupFilter) {
                            "" -> "全部分组"
                            UNGROUPED -> "未分组"
                            else -> groups.firstOrNull { it.id == groupFilter }?.name ?: "全部分组"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
        if (editing) fullWidthItem {
            SelectionBar(
                selectedCount = selected.size,
                allSelected = allSelected,
                canSelectAll = selectableIds.isNotEmpty(),
                onToggleAll = { selected = if (allSelected) emptySet() else selectableIds },
                onDelete = { deleting = visible.filter { it.id in selected } },
                hint = if (visible.any { it.state.active }) "进行中的任务结束后才可删除记录，其余任务支持批量移动分组。" else "可批量移动分组或删除任务记录。",
            )
        }
        if (editing) fullWidthItem {
            GroupMovePanel(groups, selected.size) { target ->
                val ids = selected
                editing = false
                selected = emptySet()
                model.moveTasks(ids, target)
            }
        }
        if (visible.isEmpty()) fullWidthItem { Empty("暂无任务", "在首页解析链接后，下载任务会显示在这里。") }
        items(visible, key = { it.id }, contentType = { "task" }) { task ->
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (editing) {
                        Checkbox(
                            checked = task.id in selected,
                            onCheckedChange = { toggle(task.id, it) },
                            enabled = !task.state.active,
                        )
                    }
                    Cover(task.coverPath, Modifier.size(66.dp, 54.dp), thumbnail = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(task.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(task.platform, if (task.audio) "音频" else "视频", task.output.uppercase()).filter(String::isNotBlank).joinToString(" · "),
                            color = Secondary, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallLabel(groupName(groups, task.groupId))
                        }
                    }
                    StateLabel(task.state)
                }
                val progress = task.progress
                if (task.state.active && task.state != Stage.waiting) {
                    if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                val stats = listOfNotNull(progress?.let { "${(it * 100).toInt()}%" }, task.speed?.let { "${sizeText(it)}/s" },
                    task.eta?.let { "剩余 ${timeText(it)}" }, task.bytes?.let { sizeText(it) }).filter(String::isNotBlank)
                if (stats.isNotEmpty()) Text(stats.joinToString(" · "), color = Secondary, style = MaterialTheme.typography.bodySmall)
                if (task.error.isNotBlank()) Text(task.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                if (!editing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (task.state.active) TextButton({ model.cancel(task.id) }) { Text("取消任务") }
                        if (task.state.retryable) TextButton({ model.retry(task.id) }) { Text("重试") }
                        if (!task.state.active) TextButton({ deleting = listOf(task) }) { Text("删除记录") }
                    }
                }
            }
        }
    }
    deleting.takeIf { it.isNotEmpty() }?.let { targets ->
        val count = targets.size
        AlertDialog(onDismissRequest = { deleting = emptyList() }, title = { Text("删除任务记录？") },
            text = {
                Text(if (count == 1) "已保存的媒体文件仍可在资料库管理。" else
                    "确定删除选中的 $count 条任务记录？已保存的媒体文件仍可在资料库管理。")
            },
            confirmButton = {
                TextButton({
                    val ids = targets.map { it.id }
                    deleting = emptyList()
                    if (editing) {
                        editing = false
                        selected = emptySet()
                        model.deleteTasks(ids.toSet())
                    } else model.deleteTask(ids.first())
                }) { Text(if (count == 1) "删除记录" else "删除 $count 条") }
            },
            dismissButton = { TextButton({ deleting = emptyList() }) { Text("取消") } })
    }
    if (managingGroups) GroupManagerDialog(groups, model) { managingGroups = false }
    if (pickingGroup) {
        GroupFilterDialog(
            groups = groups,
            selected = groupFilter,
            onConfirm = {
                groupFilter = it
                pickingGroup = false
            },
            onDismiss = { pickingGroup = false },
        )
    }
}
