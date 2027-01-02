package app.mediacollector.android.ui.settings

import android.os.Build
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import app.mediacollector.android.BiliLoginActivity
import app.mediacollector.android.engine.Bili
import app.mediacollector.android.engine.HIGH_BITRATE
import app.mediacollector.android.engine.HIGH_FPS
import app.mediacollector.android.engine.qualityLabel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
internal fun SettingsPage(saved: Settings, environment: Environment, model: CollectorViewModel, active: Boolean,
                          selectFolder: () -> Unit, allowLocalProxy: () -> Unit,
                          isTablet: Boolean, largeLayout: Boolean, sidebar: Boolean) {
    var height by rememberSaveable(saved.height) { mutableIntStateOf(saved.height) }
    var format by rememberSaveable(saved.audioFormat) { mutableStateOf(saved.audioFormat) }
    var quality by rememberSaveable(saved.mp3Quality) { mutableStateOf(saved.mp3Quality) }
    var concurrency by rememberSaveable(saved.concurrency) { mutableIntStateOf(saved.concurrency) }
    var proxy by rememberSaveable(saved.proxy) { mutableStateOf(saved.proxy) }
    val mib = 1024 * 1024
    var unit by rememberSaveable(saved.rateLimitBytes) {
        mutableIntStateOf(if (saved.rateLimitBytes in 1L until mib.toLong()) 1024 else mib)
    }
    var limit by rememberSaveable(saved.rateLimitBytes) {
        mutableStateOf(saved.rateLimitBytes.toBigDecimal().divide(unit.toBigDecimal()).stripTrailingZeros().toPlainString())
    }
    val rate = rateBytes(limit, unit)
    val unchanged = rate == saved.rateLimitBytes && height == saved.height && format == saved.audioFormat && quality == saved.mp3Quality &&
        concurrency == saved.concurrency && proxy == saved.proxy
    val context = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("正在检查…") }
    var signed by remember { mutableStateOf<Boolean?>(null) }
    val login = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        model.accountChanged()
        revision++
    }
    LaunchedEffect(revision, active) {
        if (!active) return@LaunchedEffect
        val hasToken = withContext(Dispatchers.IO) { Bili.token() != null }
        signed = hasToken
        status = if (hasToken) withContext(Dispatchers.IO) { Bili.account() } else "未登录"
    }
    PageGrid(largeLayout) {
        fullWidthItem { Heading("设置") }
        fullWidthItem {
            Panel {
                Text("B 站账号 · $status", style = MaterialTheme.typography.titleMedium)
                if (signed == false) Text("在应用内扫码、输入短信验证码或使用密码登录。", color = Secondary)
                Row {
                    if (signed == true) {
                        TextButton(onClick = { revision++ }) { Text("刷新状态") }
                        TextButton(onClick = {
                            Bili.logout {
                                model.accountChanged()
                                revision++
                            }
                        }) { Text("退出登录") }
                    } else if (signed == false) Button(onClick = { login.launch(Intent(context, BiliLoginActivity::class.java)) }) {
                        Text("登录 B 站")
                    }
                }
            }
        }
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
                Choice("默认视频清晰度", height, listOf(0 to "最佳可用", 4320 to "8K", 2160 to "4K", 1440 to "1440P",
                    HIGH_FPS to qualityLabel(HIGH_FPS), HIGH_BITRATE to qualityLabel(HIGH_BITRATE),
                    1080 to "1080P", 720 to "720P", 480 to "480P", 360 to "360P"), { height = it })
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("默认音频格式", format, listOf("mp3" to "MP3", "flac" to "FLAC"), { format = it }, Modifier.weight(1f))
                    Choice("MP3 音质", quality, listOf("vbr" to "高质量 VBR", "320" to "320 kbps"), { quality = it }, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choice("同时下载数", concurrency, (1..4).map { it to "$it 个" }, { concurrency = it }, Modifier.weight(1f))
                    Choice("限速单位", unit, listOf(1024 to "KiB/s", mib to "MiB/s"), { unit = it }, Modifier.weight(1f))
                }
                OutlinedTextField(value = limit, onValueChange = { limit = it }, singleLine = true,
                    label = { Text("单任务下载限速（" + (if (unit == mib) "MiB/s" else "KiB/s") + "）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(), isError = rate == null,
                    supportingText = { Text(if (rate == null) "请输入 0 或 1 KiB/s 至 1024 MiB/s 之间的数值"
                        else "0 表示不限速。保存后对新开始的任务生效。") })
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
                    concurrency = concurrency, proxy = proxy, rateLimitBytes = rate ?: return@Button)) }, enabled = rate != null && !unchanged, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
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
