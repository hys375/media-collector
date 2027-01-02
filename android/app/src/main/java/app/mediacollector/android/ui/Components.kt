package app.mediacollector.android.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mediacollector.android.data.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

internal val Ink = Color(0xFF1D2638)
internal val Secondary = Color(0xFF52617A)
internal val Background = Color(0xFFF5F7FB)
internal val Divider = Color(0xFFE1E7F0)
internal val Blue = Color(0xFF315EAF)
internal val PaleBlue = Color(0xFFE8F0FF)
internal val Shape = RoundedCornerShape(18.dp)
internal val PagePadding = PaddingValues(horizontal = 16.dp, vertical = 15.dp)

private data class CoverKey(val path: String, val size: Int, val bytes: Long, val modified: Long)
private val coverCache = object : LruCache<CoverKey, Bitmap>(8 * 1024 * 1024) {
    override fun sizeOf(key: CoverKey, value: Bitmap): Int = value.allocationByteCount
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PageGrid(largeLayout: Boolean, twoColumns: Boolean = true, content: LazyGridScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val columns = if (largeLayout && twoColumns && maxWidth >= 704.dp) 2 else 1
        val spacing = if (largeLayout) 16.dp else 12.dp
        val window = remember { LazyLayoutCacheWindow(ahead = 180.dp, behind = 160.dp) }
        val grid = rememberLazyGridState(cacheWindow = window)
        val stretch = rememberPageEdgeStretch(grid)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = grid,
            modifier = Modifier.widthIn(max = if (columns == 2) 1160.dp else 720.dp).fillMaxSize().trackEdgeContact(stretch),
            contentPadding = if (largeLayout) PaddingValues(horizontal = 24.dp, vertical = 20.dp) else PagePadding,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            overscrollEffect = stretch,
            content = content
        )
    }
}

internal fun LazyGridScope.fullWidthItem(content: @Composable () -> Unit) {
    item(span = { GridItemSpan(maxLineSpan) }) { content() }
}

@Composable
internal fun Heading(title: String, description: String = "") {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (description.isNotBlank()) Text(description, color = Secondary, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier = modifier.fillMaxWidth(), color = Color.White, shape = Shape, border = BorderStroke(1.dp, Divider)) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
internal fun SmallLabel(text: String, ink: Color = Blue, fill: Color = PaleBlue) {
    Surface(shape = RoundedCornerShape(7.dp), color = fill) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), color = ink, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun StateLabel(state: Stage) {
    when (state) {
        Stage.completed -> SmallLabel(state.label, Color(0xFF18654B), Color(0xFFE4F5EE))
        Stage.failed -> SmallLabel(state.label, Color(0xFFA02639), Color(0xFFFFEAF0))
        Stage.interrupted -> SmallLabel(state.label, Color(0xFF784E00), Color(0xFFFFF4D6))
        Stage.cancelled -> SmallLabel(state.label, Secondary, Background)
        else -> SmallLabel(state.label)
    }
}

@Composable
internal fun Cover(path: String, modifier: Modifier = Modifier, thumbnail: Boolean = false) {
    val size = if (thumbnail) with(LocalDensity.current) { 72.dp.roundToPx() } else 0
    val bitmap by key(path, size) {
        produceState<Bitmap?>(null) {
            if (path.isNotBlank()) value = withContext(Dispatchers.IO) {
                val file = File(path)
                if (!file.isFile) return@withContext null
                val cacheKey = CoverKey(path, size, file.length(), file.lastModified())
                coverCache.get(cacheKey) ?: run {
                    val options = BitmapFactory.Options()
                    if (size > 0) {
                        options.inJustDecodeBounds = true
                        BitmapFactory.decodeFile(path, options)
                        options.inJustDecodeBounds = false
                        options.inSampleSize = 1
                        val shortest = minOf(options.outWidth, options.outHeight)
                        while (shortest / options.inSampleSize / 2 >= size) options.inSampleSize *= 2
                    }
                    BitmapFactory.decodeFile(path, options)?.also {
                        it.prepareToDraw()
                        coverCache.put(cacheKey, it)
                    }
                }
            }
        }
    }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(PaleBlue), contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Outlined.PlayArrow, null, tint = Blue, modifier = Modifier.size(26.dp))
    }
}

@Composable
internal fun <T> Choice(label: String, selection: T, options: List<Pair<T, String>>, change: (T) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        if (label.isNotBlank()) Text(label, color = Secondary, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(10.dp)) {
                Text(options.firstOrNull { it.first == selection }?.second ?: selection.toString(), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, name) -> DropdownMenuItem(text = { Text(name) }, onClick = { expanded = false; change(value) }) }
            }
        }
    }
}

@Composable
internal fun Empty(title: String, description: String) {
    Panel { Text(title, fontWeight = FontWeight.SemiBold); Text(description, color = Secondary, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
internal fun SelectionBar(
    selectedCount: Int,
    allSelected: Boolean,
    canSelectAll: Boolean,
    onToggleAll: () -> Unit,
    onDelete: () -> Unit,
    deleteLabel: String = "删除选中",
    hint: String = "",
) {
    Panel {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onToggleAll, enabled = canSelectAll) {
                Text(if (allSelected) "取消全选" else "全选")
            }
            Text(
                if (selectedCount > 0) "已选择 $selectedCount 项" else "请选择项目",
                color = Secondary,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = onDelete,
                enabled = selectedCount > 0,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) {
                Text("$deleteLabel ($selectedCount)")
            }
        }
        if (hint.isNotBlank()) {
            Text(hint, color = Secondary, style = MaterialTheme.typography.bodySmall)
        }
    }
}

internal fun sizeText(bytes: Long?): String {
    if (bytes == null || bytes < 0) return ""
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var size = bytes.toDouble()
    var unit = 0
    while (size >= 1024 && unit < units.lastIndex) { size /= 1024; unit++ }
    return if (unit == 0) "$bytes B" else String.format(Locale.ROOT, "%.1f %s", size, units[unit])
}

internal fun timeText(seconds: Long): String = when {
    seconds >= 3600 -> "${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分"
    seconds >= 60 -> "${seconds / 60} 分 ${seconds % 60} 秒"
    else -> "$seconds 秒"
}

internal fun dateText(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))
