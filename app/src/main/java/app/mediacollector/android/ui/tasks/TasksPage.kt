package app.mediacollector.android.ui.tasks

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.data.DownloadTask
import app.mediacollector.android.data.Stage
import app.mediacollector.android.ui.*

@Composable
internal fun TasksPage(tasks: List<DownloadTask>, model: CollectorViewModel, largeLayout: Boolean) {
    var onlyActive by rememberSaveable { mutableStateOf(false) }
    var delete by remember { mutableStateOf<DownloadTask?>(null) }
    val active = tasks.count { it.state.active }
    val visible = if (onlyActive) tasks.filter { it.state.active } else tasks
    PageGrid(largeLayout) {
        fullWidthItem { Heading("下载任务", if (active > 0) "$active 个任务等待或进行中" else "查看处理进度和任务记录。") }
        fullWidthItem {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!onlyActive, { onlyActive = false }, { Text("全部任务") })
                FilterChip(onlyActive, { onlyActive = true }, { Text("待处理") })
            }
        }
        if (visible.isEmpty()) fullWidthItem { Empty("暂无任务", "在首页解析链接后，下载任务会显示在这里。") }
        items(visible, key = { it.id }) { task ->
            Panel {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Cover(task.coverPath, Modifier.size(66.dp, 54.dp), thumbnail = true)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(task.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(task.platform, if (task.audio) "音频" else "视频", task.output.uppercase()).filter(String::isNotBlank).joinToString(" · "),
                            color = Secondary, style = MaterialTheme.typography.bodySmall)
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (task.state.active) TextButton({ model.cancel(task.id) }) { Text("取消任务") }
                    if (task.state.retryable) TextButton({ model.retry(task.id) }) { Text("重试") }
                    if (!task.state.active) TextButton({ delete = task }) { Text("删除记录") }
                }
            }
        }
    }
    delete?.let { task ->
        AlertDialog(onDismissRequest = { delete = null }, title = { Text("删除任务记录？") },
            text = { Text("已保存的媒体文件仍可在资料库管理。") },
            confirmButton = { TextButton({ delete = null; model.deleteTask(task.id) }) { Text("删除记录") } },
            dismissButton = { TextButton({ delete = null }) { Text("取消") } })
    }
}
