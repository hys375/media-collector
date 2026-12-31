package app.mediacollector.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.data.MediaGroup
import app.mediacollector.android.data.MediaItem

internal const val UNGROUPED = "__ungrouped"

internal fun groupName(groups: List<MediaGroup>, groupId: String?): String =
    if (groupId == null) "未分组" else groups.firstOrNull { it.id == groupId }?.name ?: "未知分组"

internal fun groupOptions(groups: List<MediaGroup>): List<Pair<String, String>> =
    listOf(UNGROUPED to "未分组") + groups.map { it.id to it.name }

@Composable
internal fun GroupPickerDialog(
    groups: List<MediaGroup>,
    selectedId: String?,
    onConfirm: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val initial = selectedId?.takeIf { id -> groups.any { it.id == id } } ?: UNGROUPED
    var choice by remember(selectedId, groups) { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择保存分组") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                groupOptions(groups).forEach { (id, name) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { choice = id }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == id, onClick = { choice = id })
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (groups.isEmpty()) {
                    Text(
                        "还没有分组，可以在“管理分组”中创建。",
                        color = Secondary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton({ onConfirm(if (choice == UNGROUPED) null else choice) }) { Text("确定") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun GroupFilterDialog(
    groups: List<MediaGroup>,
    selected: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = listOf("" to "全部分组") + groupOptions(groups)
    var choice by remember(selected, groups) {
        mutableStateOf(options.firstOrNull { it.first == selected }?.first ?: "")
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择分组") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                options.forEach { (id, name) ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { choice = id }
                            .padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == id, onClick = { choice = id })
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = {
            TextButton({ onConfirm(choice) }) { Text("确定") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun GroupMovePanel(groups: List<MediaGroup>, selectedCount: Int, onMove: (String?) -> Unit) {
    var target by remember(groups) { mutableStateOf(UNGROUPED) }
    Panel {
        Choice("批量移动到分组", target, groupOptions(groups), { target = it }, Modifier.fillMaxWidth())
        Button(
            onClick = { onMove(if (target == UNGROUPED) null else target) },
            enabled = selectedCount > 0,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("移动分组 ($selectedCount)") }
    }
}

@Composable
internal fun GroupManagerDialog(groups: List<MediaGroup>, model: CollectorViewModel, onDismiss: () -> Unit) {
    var newName by remember { mutableStateOf("") }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editingName by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<MediaGroup?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("分组管理") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(40) },
                        label = { Text("新分组名称") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { model.createGroup(newName); newName = "" },
                        enabled = newName.trim().isNotEmpty(),
                    ) { Text("新建") }
                }
                if (groups.isEmpty()) {
                    Text("还没有分组，输入名称创建一个吧。", color = Secondary, style = MaterialTheme.typography.bodySmall)
                }
                groups.forEach { group ->
                    if (editingId == group.id) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = editingName,
                                onValueChange = { editingName = it.take(40) },
                                label = { Text("分组名称") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { model.renameGroup(group.id, editingName); editingId = null },
                                enabled = editingName.trim().isNotEmpty(),
                            ) { Text("保存") }
                            TextButton({ editingId = null }) { Text("取消") }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                group.name,
                                Modifier.weight(1f),
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton({ editingId = group.id; editingName = group.name }) { Text("重命名") }
                            TextButton({ deleting = group }) { Text("删除") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("完成") } },
    )
    deleting?.let { group ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除分组？") },
            text = { Text("删除「${group.name}」？其中的任务和媒体不会被删除，将改为未分组。") },
            confirmButton = {
                TextButton({
                    model.deleteGroup(group.id)
                    deleting = null
                }) { Text("删除分组") }
            },
            dismissButton = { TextButton({ deleting = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun MediaEditDialog(item: MediaItem, groups: List<MediaGroup>, model: CollectorViewModel, onDismiss: () -> Unit) {
    var title by remember(item.id) { mutableStateOf(item.title) }
    var author by remember(item.id) { mutableStateOf(item.author) }
    var group by remember(item.id) { mutableStateOf(item.groupId ?: UNGROUPED) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑媒体资料") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(200) },
                    label = { Text("标题") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = author,
                    onValueChange = { author = it.take(200) },
                    label = { Text("创作者") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Choice("分组", group, groupOptions(groups), { group = it }, Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    model.editMedia(item, title, author, if (group == UNGROUPED) null else group)
                    onDismiss()
                },
                enabled = title.trim().isNotEmpty(),
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onDismiss) { Text("取消") } },
    )
}
