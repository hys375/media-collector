package app.mediacollector.android

import android.app.Application
import androidx.room.Room
import app.mediacollector.android.data.CollectorDatabase
import app.mediacollector.android.download.DownloadRepository
import app.mediacollector.android.engine.MediaEngine
import app.mediacollector.android.storage.MediaStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class CollectorApp : Application() {
    override fun onCreate() {
        super.onCreate()
        cacheDir.listFiles()?.filter { it.name.startsWith("bili-") && it.extension == "cookies" }?.forEach { it.delete() }
    }

    private val process = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val storage by lazy { MediaStorage(this) }
    val engine by lazy { MediaEngine(this) }
    private val database by lazy {
        Room.databaseBuilder(this, CollectorDatabase::class.java, "collector.db")
            .addMigrations(CollectorDatabase.MIGRATION_1_2, CollectorDatabase.MIGRATION_2_3, CollectorDatabase.MIGRATION_3_4).build()
    }
    val downloads by lazy { DownloadRepository(this, database, engine, storage) }
    val restored by lazy { process.async { downloads.restore() } }
}
