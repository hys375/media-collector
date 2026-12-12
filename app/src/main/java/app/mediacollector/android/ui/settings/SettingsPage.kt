package app.mediacollector.android.ui.settings

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.mediacollector.android.BuildConfig
import app.mediacollector.android.data.Settings
import app.mediacollector.android.ui.*

@Composable
internal fun SettingsPage(saved: Settings, environment: Environment, model: CollectorViewModel,
                          selectFolder: () -> Unit, allowLocalProxy: () -> Unit,
                          isTablet: Boolean, largeLayout: Boolean, sidebar: Boolean) {
    var height by rememberSaveable(saved.height) { mutableIntStateOf(saved.height) }
    var format by rememberSaveable(saved.audioFormat) { mutableStateOf(saved.audioFormat) }
    var quality by rememberSaveable(saved.mp3Quality) { mutableStateOf(saved.mp3Quality) }
    var concurrency by rememberSaveable(saved.concurrency) { mutableIntStateOf(saved.concurrency) }
    var proxy by rememberSaveable(saved.proxy) { mutableStateOf(saved.proxy) }
    val unchanged = height == saved.height && format == saved.audioFormat && quality == saved.mp3Quality &&
        concurrency == saved.concurrency && proxy == saved.proxy
    PageGrid(largeLayout) {
        fullWidthItem { Heading("设置", "管理显示布局、下载偏好和网络连接。") }
        fullWidthItem {
            Panel {
                Text("设备与布局", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                EnvironmentRow("设备识别", if (isTablet) "平板或大屏设备" else "手机屏幕")
                EnvironmentRow("当前布局", when {
                    largeLayout -> "平板适配 · 已自动启用"
                    isTablet -> "紧凑布局 · 当前窗口较小"
                    else -> "手机布局"
                })
                if (isTablet || largeLayout) Text(
                    when {
                        sidebar -> "侧边导航，内容随可用宽度分栏。"
                        largeLayout -> "底部导航，内容随可用宽度分栏。"
                        else -> "窗口变宽后会自动恢复平板布局。"
                    }, color = Secondary, style = MaterialTheme.typography.bodySmall
                )
            }
        }
        item {
            Panel {
                Text("下载偏好", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("默认视频清晰度", height, listOf(0 to "最佳可用", 1080 to "1080P", 720 to "720P", 480 to "480P"),
                        { height = it }, Modifier.weight(1f))
                    Choice("默认音频格式", format, listOf("mp3" to "MP3", "flac" to "FLAC"), { format = it }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("MP3 音质", quality, listOf("vbr" to "高质量 VBR", "320" to "320 kbps"), { quality = it }, Modifier.weight(1f))
                    Choice("同时下载数", concurrency, (1..4).map { it to "$it 个" }, { concurrency = it }, Modifier.weight(1f))
                }
            }
        }
        item {
            Panel {
                Text("文件保存", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(model.directoryLabel(saved.tree), color = Secondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(selectFolder, shape = RoundedCornerShape(10.dp)) { Text("选择目录") }
                    if (saved.tree.isNotBlank()) TextButton({ model.directory(null) }) { Text("恢复默认") }
                }
            }
        }
        item {
            Panel {
                Text("网络", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(proxy, { proxy = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("可选代理") },
                    placeholder = { Text("http://主机:端口") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    supportingText = { Text("留空直连。支持 HTTP 和 SOCKS5。") })
                if (Build.VERSION.SDK_INT >= 37 && proxy.isNotBlank()) TextButton(allowLocalProxy) { Text("允许连接局域网代理") }
                Button(onClick = { model.saveSettings(saved.copy(height = height, audioFormat = format, mp3Quality = quality,
                    concurrency = concurrency, proxy = proxy)) }, enabled = !unchanged, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text("保存设置") }
            }
        }
        item {
            Panel {
                Text("运行环境", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                EnvironmentRow("yt-dlp", environment.extractor.ifBlank { "检查中" })
                EnvironmentRow("FFmpeg / FFprobe", environment.ffmpeg.ifBlank { "检查中" })
                EnvironmentRow("设备可用空间", environment.space?.let(::sizeText) ?: "–")
                EnvironmentRow("应用版本", BuildConfig.VERSION_NAME)
                TextButton(model::refreshEnvironment, enabled = !environment.checking) { Text("重新检查") }
            }
        }
    }
}

@Composable
private fun EnvironmentRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = Secondary)
        if (value == "不可用") SmallLabel(value, MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.errorContainer)
        else Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}
