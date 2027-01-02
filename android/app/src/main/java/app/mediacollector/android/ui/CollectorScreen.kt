package app.mediacollector.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mediacollector.android.R
import app.mediacollector.android.ui.home.HomePage
import app.mediacollector.android.ui.library.LibraryPage
import app.mediacollector.android.ui.settings.SettingsPage
import app.mediacollector.android.ui.tasks.TasksPage
import kotlin.math.roundToInt

private val colorScheme = lightColorScheme(primary = Blue, onPrimary = Color.White, primaryContainer = PaleBlue,
    onPrimaryContainer = Color(0xFF1C3C76), background = Background, onBackground = Ink, surface = Color.White,
    secondaryContainer = PaleBlue, onSecondaryContainer = Color(0xFF1C3C76),
    onSurface = Ink, surfaceVariant = Background, onSurfaceVariant = Secondary, outline = Color(0xFF6E7E98),
    outlineVariant = Divider, error = Color(0xFFAD253C))

private val tabs = listOf(Triple("home", "首页", Icons.Outlined.Home), Triple("tasks", "任务", Icons.AutoMirrored.Outlined.List),
    Triple("library", "资料库", Icons.Outlined.PlayArrow), Triple("settings", "设置", Icons.Outlined.Settings))

@Composable
fun CollectorScreen(model: CollectorViewModel, isTablet: Boolean, requestDownload: () -> Unit,
                    selectFolder: () -> Unit, allowLocalProxy: () -> Unit, selectVideo: () -> Unit) {
    val height = LocalConfiguration.current.screenHeightDp
    MaterialTheme(colorScheme = colorScheme) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val largeLayout = maxWidth >= 600.dp && height >= 480
            val sidebar = largeLayout && maxWidth >= 840.dp
            CollectorNavigation(model, requestDownload, selectFolder, allowLocalProxy, selectVideo, isTablet, largeLayout, sidebar)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectorNavigation(model: CollectorViewModel, requestDownload: () -> Unit, selectFolder: () -> Unit,
                                allowLocalProxy: () -> Unit, selectVideo: () -> Unit,
                                isTablet: Boolean, largeLayout: Boolean, sidebar: Boolean) {
    val pager = rememberPagerState { tabs.size }
    val dragMotion = rememberHorizontalDragMotion()
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    val groups by model.groups.collectAsStateWithLifecycle()
    val visiblePage = remember(pager, dragMotion, direction) { derivedStateOf {
        val offset = dragMotion.offset
        if (offset == 0f) pager.currentPage else {
            val visualPosition = pager.currentPage + pager.currentPageOffsetFraction -
                direction * offset / pager.layoutInfo.pageSize.coerceAtLeast(1)
            visualPosition.roundToInt().coerceIn(tabs.indices)
        }
    } }
    val focus = LocalFocusManager.current
    val messages = remember { SnackbarHostState() }

    fun selectPage(page: Int) {
        if (page !in tabs.indices || (page == pager.settledPage && !pager.isScrollInProgress)) return
        focus.clearFocus()
        dragMotion.clear()
        pager.requestScrollToPage(page)
    }
    PagerBack(pager) { selectPage(0) }
    LaunchedEffect(model, pager, focus) {
        model.routes.collect { route -> selectPage(tabs.indexOfFirst { it.first == route }) }
    }
    LaunchedEffect(model) { model.messages.collect { messages.showSnackbar(it, withDismissAction = true) } }
    LaunchedEffect(model, pager) {
        snapshotFlow { tabs[pager.settledPage].first == "settings" }.collect { selected ->
            if (selected) model.settingsOpened()
        }
    }
    Scaffold(
        containerColor = Background,
        topBar = {
            TopAppBar(title = { Text("Media Collector", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
                navigationIcon = { Icon(painterResource(R.drawable.ic_collector), null,
                    Modifier.padding(start = 16.dp, end = 8.dp).size(34.dp), tint = Color.Unspecified) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White))
        },
        bottomBar = {
            if (!sidebar) BottomTabs(visiblePage, ::selectPage)
        },
        snackbarHost = { SnackbarHost(messages) }
    ) { insets ->
        Row(Modifier.padding(insets).fillMaxSize()) {
            if (sidebar) {
                SideTabs(visiblePage, ::selectPage)
                VerticalDivider(color = Divider)
            }
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            MediaPager(state = pager, modifier = Modifier.weight(1f).fillMaxHeight(),
                userScrollEnabled = !imeVisible, dragMotion = dragMotion, key = { tabs[it].first }) { page ->
                when (tabs[page].first) {
                    "home" -> {
                        val state by model.home.collectAsStateWithLifecycle()
                        HomePage(state, groups, model, requestDownload, selectVideo, largeLayout)
                    }
                    "tasks" -> {
                        val tasks by model.tasks.collectAsStateWithLifecycle()
                        TasksPage(tasks, groups, model, largeLayout)
                    }
                    "library" -> {
                        val items by model.media.collectAsStateWithLifecycle()
                        LibraryPage(items, groups, model, largeLayout)
                    }
                    "settings" -> {
                        val settings by model.settings.collectAsStateWithLifecycle()
                        val env by model.environment.collectAsStateWithLifecycle()
                        SettingsPage(settings, env, model, pager.settledPage == page, selectFolder, allowLocalProxy, isTablet, largeLayout, sidebar)
                    }
                }
            }
        }
    }
}

@Composable
private fun PagerBack(pager: PagerState, goHome: () -> Unit) {
    BackHandler(enabled = pager.settledPage != 0, onBack = goHome)
}

@Composable
private fun BottomTabs(selection: State<Int>, selectPage: (Int) -> Unit) {
    val selectedPage by selection
    Surface(color = Color.White) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(color = Divider)
            NavigationBar(Modifier.widthIn(max = 640.dp), containerColor = Color.White, tonalElevation = 0.dp) {
                tabs.forEachIndexed { index, (_, label, icon) ->
                    BottomTab(label, icon, selected = index == selectedPage, onClick = { selectPage(index) },
                        modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SideTabs(selection: State<Int>, selectPage: (Int) -> Unit) {
    val selectedPage by selection
    Column(Modifier.width(156.dp).fillMaxHeight().background(Color.White)
        .padding(horizontal = 12.dp, vertical = 18.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        tabs.forEachIndexed { index, (_, label, icon) ->
            SideTab(label, icon, selected = index == selectedPage, onClick = { selectPage(index) })
        }
    }
}

@Composable
private fun BottomTab(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val ink = if (selected) Blue else Secondary
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier.heightIn(min = 80.dp).selectable(
            selected = selected,
            interactionSource = interactionSource,
            indication = null,
            role = Role.Tab,
            onClick = onClick
        ),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Box(
            Modifier.size(64.dp, 32.dp)
                .clip(CircleShape)
                .background(if (selected) PaleBlue else Color.Transparent)
                .indication(interactionSource, ripple(bounded = false)),
            contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = ink)
        }
        Text(label, Modifier.padding(top = 4.dp), color = ink, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun SideTab(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit) {
    val ink = if (selected) Blue else Secondary
    Surface(color = if (selected) PaleBlue else Color.Transparent, shape = CircleShape) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = ink)
            Text(label, color = ink, style = MaterialTheme.typography.labelLarge)
        }
    }
}
