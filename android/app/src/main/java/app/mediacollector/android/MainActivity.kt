package app.mediacollector.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.ui.platform.LocalConfiguration
import app.mediacollector.android.ui.CollectorScreen
import app.mediacollector.android.ui.CollectorViewModel

class MainActivity : ComponentActivity() {
    private val model: CollectorViewModel by viewModels()
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { model.enqueue() }
    private val network = registerForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (allowed) model.notifyUser("已允许连接局域网代理。")
    }
    private val folders = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.directory(uri)
    }
    private val videos = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.localVideo(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.light(0, 0), SystemBarStyle.light(0, 0))
        if (savedInstanceState == null) route(intent)
        setContent {
            val configuration = LocalConfiguration.current
            val shortestDisplaySideDp = if (Build.VERSION.SDK_INT >= 30) {
                val bounds = windowManager.maximumWindowMetrics.bounds
                minOf(bounds.width(), bounds.height()) * 160f / configuration.densityDpi
            } else {
                configuration.smallestScreenWidthDp.toFloat()
            }
            CollectorScreen(model, isTablet = shortestDisplaySideDp >= 600, requestDownload = ::download,
                selectFolder = { folders.launch(null) }, allowLocalProxy = {
                    if (Build.VERSION.SDK_INT >= 37) network.launch("android.permission.ACCESS_LOCAL_NETWORK")
                }, selectVideo = { videos.launch(arrayOf("video/mp4")) })
        }
    }

    override fun onResume() { super.onResume(); model.resumeQueued() }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); route(intent) }

    private fun route(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) intent.getStringExtra(Intent.EXTRA_TEXT)?.let(model::receive)
        if (intent.getBooleanExtra("open_tasks", false)) model.tasksRequested()
    }

    private fun download() {
        val prefs = getPreferences(MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !prefs.getBoolean("requested_notifications", false)) {
            prefs.edit().putBoolean("requested_notifications", true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else model.enqueue()
    }
}
