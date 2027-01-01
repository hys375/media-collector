package app.mediacollector.android.ui.home

import app.mediacollector.android.engine.qualityLabel
import android.content.ClipboardManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.R
import app.mediacollector.android.data.MediaGroup
import app.mediacollector.android.ui.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePage(state: HomeState, groups: List<MediaGroup>, model: CollectorViewModel, download: () -> Unit,
                      selectVideo: () -> Unit, largeLayout: Boolean) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val inspect = { focus.clearFocus(); model.inspect() }
    var managingGroups by remember { mutableStateOf(false) }
    var pickingGroup by remember { mutableStateOf(false) }
    PageGrid(largeLayout, twoColumns = state.info != null) {
        fullWidthItem {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                Box(Modifier.weight(1f)) {
                    Heading("提取媒体")
                }
                TextButton({ managingGroups = true }) { Text("管理分组") }
            }
        }
        item {
            Panel {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(selected = !state.audio, onClick = { model.mode(false) },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = { Icon(painterResource(R.drawable.ic_video), null, Modifier.size(18.dp)) }) { Text("视频下载") }
                    SegmentedButton(selected = state.audio, onClick = { model.mode(true) },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = { Icon(painterResource(R.drawable.ic_music), null, Modifier.size(18.dp)) }) { Text("音频提取") }
                }
                val local = state.localVideo
                if (local != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(local.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        IconButton(onClick = { model.input("") }, enabled = !state.adding) { Icon(Icons.Outlined.Close, "清除本地视频") }
                    }
                    if (state.audio) Choice("输出格式", state.format, listOf("mp3" to "MP3", "flac" to "FLAC"), model::chooseFormat)
                    Button(onClick = download, enabled = !state.adding,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        Text(if (state.adding) "正在添加任务" else if (state.audio) "提取 ${state.format.uppercase()}" else "保存 MP4 副本")
                    }
                } else {
                    OutlinedTextField(value = state.input, onValueChange = model::input, label = { Text("视频链接、BV 号或 AV 号") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp), isError = state.error.isNotBlank(),
                    trailingIcon = {
                        if (state.input.isNotEmpty()) IconButton(onClick = { model.input("") }) { Icon(Icons.Outlined.Close, "清空链接") }
                        else TextButton(onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            if (text.isNullOrBlank()) model.notifyUser("剪贴板没有可粘贴的文字。") else model.input(text)
                        }) { Text("粘贴") }
                    }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (state.input.isNotBlank() && !state.parsing) inspect() }))
                    Button(onClick = inspect, enabled = state.input.isNotBlank() && !state.parsing && !state.adding,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        if (state.parsing) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(if (state.parsing) "正在解析" else "解析链接")
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(selectVideo, enabled = !state.adding) { Text("选择本地视频") }
                    OutlinedButton(
                        onClick = { pickingGroup = true },
                        enabled = !state.adding,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text("分组：", color = Secondary, style = MaterialTheme.typography.labelMedium)
                        Text(groupName(groups, state.groupId), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 150.dp))
                    }
                }
                if (state.error.isNotBlank()) Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
        }
        state.info?.let { info ->
            item {
                Panel {
                    Cover(state.cover, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                    Text(info.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    if (info.author.isNotBlank()) Text(info.author, color = Secondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallLabel(info.platform)
                        if (info.access.isNotEmpty()) SmallLabel(info.access)
                        if (info.duration > 0) SmallLabel(timeText(info.duration))
                    }
                    val supported = if (state.audio) info.audio != null else info.videoStreams.isNotEmpty()
                    if (state.audio) {
                        info.audio?.let { audio ->
                            val bitrate = if (audio.rate > 0) " · ${audio.rate.toInt()} kbps" else ""
                            Text("来源音轨 · ${audio.audio}$bitrate", color = Secondary, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (supported) Choice("输出格式", state.format, listOf("mp3" to "MP3", "flac" to "FLAC"), model::chooseFormat)
                        if (state.format == "flac") Text("有损音源转换成 FLAC 不会恢复已经丢失的音质。", color = Secondary, style = MaterialTheme.typography.bodySmall)
                    } else if (supported) {
                        Choice("MP4 清晰度", state.height, listOf(0 to "最佳可用") + info.heights.map { height ->
                            val fps = info.videoStreams.filter { it.option == height }.maxOfOrNull { it.fps } ?: 0.0
                            height to (qualityLabel(height) + if (fps > 0 && info.platform == "Bilibili") " · ${Math.round(fps)} fps" else "")
                        }, model::chooseHeight)
                    }
                    if (!supported) Text(if (state.audio) "这个来源没有可用音轨。" else "这个来源没有可用视频流。", color = MaterialTheme.colorScheme.error)
                    if (info.collection && supported) Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(state.collection, onCheckedChange = model::chooseCollection)
                        Text("下载整个合集（如果可用）")
                    }
                    Button(onClick = download, enabled = supported && !state.adding, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)) {
                        Text(if (state.adding) "正在添加任务" else if (state.audio) "提取 ${state.format.uppercase()}" else "下载 MP4")
                    }
                }
            }
        }
        if (state.info == null && state.localVideo == null && !state.parsing) {
            item { Text("支持Bilibili及部分兼容站点。请保存有权下载的内容。", color = Secondary, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (pickingGroup) {
        GroupPickerDialog(
            groups = groups,
            selectedId = state.groupId,
            onConfirm = {
                model.chooseGroup(it)
                pickingGroup = false
            },
            onDismiss = { pickingGroup = false },
        )
    }
    if (managingGroups) GroupManagerDialog(groups, model) { managingGroups = false }
}
