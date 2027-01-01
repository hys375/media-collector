package app.mediacollector.android.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

enum class Stage(val label: String) {
    waiting("等待中"), inspecting("解析中"), downloading("下载中"), processing("处理中"),
    completed("已完成"), failed("已失败"), cancelled("已取消"), interrupted("已中断");

    val active get() = this in setOf(waiting, inspecting, downloading, processing)
    val retryable get() = this in setOf(failed, cancelled, interrupted)
}

@Entity(tableName = "download_tasks")
data class DownloadTask(
    @PrimaryKey val id: String,
    val url: String,
    val output: String,
    val height: Int,
    val mp3Quality: String,
    val tree: String,
    val title: String = "等待解析",
    val author: String = "",
    val videoId: String = "",
    val platform: String = "",
    val coverPath: String = "",
    val stage: String = Stage.waiting.name,
    val progress: Float? = null,
    val speed: Long? = null,
    val eta: Long? = null,
    val bytes: Long? = null,
    val outputUri: String = "",
    val pendingUri: String = "",
    val created: Long = System.currentTimeMillis(),
    val finished: Long? = null,
    val error: String = "",
    val attempt: Int = 1,
    val groupId: String? = null
) {
    val state get() = Stage.valueOf(stage)
    val audio get() = output != "mp4"
}

@Entity(tableName = "media_items")
data class MediaItem(
    @PrimaryKey val id: String,
    val source: String,
    val uri: String,
    val fileName: String,
    val directory: String,
    val title: String,
    val author: String,
    val platform: String,
    val format: String,
    val coverPath: String,
    val bytes: Long,
    val duration: Long,
    val streams: String,
    val created: Long,
    val groupId: String? = null
) {
    val audio get() = format != "mp4"
}

@Entity(tableName = "media_groups")
data class MediaGroup(
    @PrimaryKey val id: String,
    val name: String,
    val created: Long = System.currentTimeMillis()
)

@Entity(tableName = "app_settings")
data class Settings(
    @PrimaryKey val id: Int = 1,
    val height: Int = 0,
    val audioFormat: String = "mp3",
    val mp3Quality: String = "vbr",
    val concurrency: Int = 2,
    val tree: String = "",
    val proxy: String = "",
    @androidx.room.ColumnInfo(defaultValue = "0") val rateLimitBytes: Long = 0
)

@Dao
interface CollectorDao {
    @Query("SELECT * FROM download_tasks ORDER BY created DESC") fun tasks(): Flow<List<DownloadTask>>
    @Query("SELECT * FROM download_tasks WHERE stage IN ('waiting','inspecting','downloading','processing') ORDER BY created") suspend fun active(): List<DownloadTask>
    @Query("SELECT * FROM download_tasks WHERE stage = 'waiting' ORDER BY created LIMIT :count") suspend fun waiting(count: Int): List<DownloadTask>
    @Query("SELECT * FROM download_tasks WHERE id = :id") suspend fun task(id: String): DownloadTask?
    @Query("SELECT * FROM download_tasks WHERE pendingUri != ''") suspend fun pendingFiles(): List<DownloadTask>
    @Insert suspend fun enqueue(items: List<DownloadTask>)

    @Query("UPDATE download_tasks SET stage='inspecting' WHERE id=:id AND attempt=:attempt AND stage='waiting'")
    suspend fun claim(id: String, attempt: Int): Int
    @Query("UPDATE download_tasks SET title=:title,author=:author,videoId=:videoId,platform=:platform,coverPath=:cover WHERE id=:id AND attempt=:attempt")
    suspend fun identify(id: String, attempt: Int, title: String, author: String, videoId: String, platform: String, cover: String): Int

    @Query("UPDATE download_tasks SET stage=:stage,progress=:progress,speed=:speed,eta=:eta,bytes=:bytes WHERE id=:id AND attempt=:attempt AND stage IN ('inspecting','downloading','processing')")
    suspend fun update(id: String, attempt: Int, stage: String, progress: Float?, speed: Long?, eta: Long?, bytes: Long?): Int

    @Query("UPDATE download_tasks SET pendingUri=:uri WHERE id=:id AND attempt=:attempt")
    suspend fun pending(id: String, attempt: Int, uri: String): Int
    @Query("UPDATE download_tasks SET stage='completed',progress=1.0,speed=NULL,eta=NULL,bytes=:bytes,outputUri=:uri,pendingUri='',finished=:whenMs WHERE id=:id AND attempt=:attempt AND stage='processing'")
    suspend fun finish(id: String, attempt: Int, uri: String, bytes: Long, whenMs: Long): Int

    @Query("UPDATE download_tasks SET stage=:next,error=:message,finished=:whenMs,speed=NULL,eta=NULL WHERE id=:id AND attempt=:attempt AND stage IN ('waiting','inspecting','downloading','processing')")
    suspend fun stop(id: String, attempt: Int, next: String, message: String, whenMs: Long): Int

    @Query("UPDATE download_tasks SET stage='interrupted',speed=NULL,eta=NULL,error='下载已中断，可以重试。',finished=:whenMs WHERE stage IN ('waiting','inspecting','downloading','processing')")
    suspend fun interrupt(whenMs: Long)

    @Query("UPDATE download_tasks SET attempt=attempt+1,stage='waiting',progress=NULL,speed=NULL,eta=NULL,bytes=NULL,error='',finished=NULL WHERE id=:id AND pendingUri='' AND stage IN ('failed','interrupted','cancelled')")
    suspend fun retry(id: String): Int

    @Query("DELETE FROM download_tasks WHERE id=:id AND pendingUri='' AND stage IN ('completed','failed','cancelled','interrupted')")
    suspend fun deleteTask(id: String): Int

    @Query("SELECT * FROM media_items ORDER BY created DESC") fun media(): Flow<List<MediaItem>>
    @Insert suspend fun insertMedia(item: MediaItem)
    @Query("DELETE FROM media_items WHERE id=:id") suspend fun deleteMedia(id: String)
    @Query("UPDATE media_items SET title=:title, author=:author, groupId=:groupId WHERE id=:id")
    suspend fun editMedia(id: String, title: String, author: String, groupId: String?): Int
    @Query("UPDATE media_items SET groupId=:groupId WHERE id=:id") suspend fun setMediaGroup(id: String, groupId: String?): Int
    @Query("UPDATE media_items SET groupId=NULL WHERE groupId=:groupId") suspend fun clearMediaGroup(groupId: String)

    @Query("SELECT * FROM media_groups ORDER BY created, name") fun groups(): Flow<List<MediaGroup>>
    @Query("SELECT * FROM media_groups WHERE id=:id") suspend fun group(id: String): MediaGroup?
    @Query("SELECT * FROM media_groups WHERE lower(name)=lower(:name) AND id!=:excludeId LIMIT 1")
    suspend fun duplicateGroup(name: String, excludeId: String): MediaGroup?
    @Insert suspend fun insertGroup(group: MediaGroup)
    @Query("UPDATE media_groups SET name=:name WHERE id=:id") suspend fun renameGroup(id: String, name: String): Int
    @Query("DELETE FROM media_groups WHERE id=:id") suspend fun deleteGroup(id: String): Int
    @Query("UPDATE download_tasks SET groupId=:groupId WHERE id=:id") suspend fun setTaskGroup(id: String, groupId: String?): Int
    @Query("UPDATE download_tasks SET groupId=NULL WHERE groupId=:groupId") suspend fun clearTaskGroup(groupId: String)

    @Query("SELECT * FROM app_settings WHERE id=1") fun settings(): Flow<Settings?>
    @Query("SELECT * FROM app_settings WHERE id=1") suspend fun preferences(): Settings?
    @Upsert suspend fun save(settings: Settings)
}

@Database(entities = [DownloadTask::class, MediaItem::class, MediaGroup::class, Settings::class], version = 4, exportSchema = true)
abstract class CollectorDatabase : RoomDatabase() {
    abstract fun dao(): CollectorDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN attempt INTEGER NOT NULL DEFAULT 1")
            }
        }
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE app_settings ADD COLUMN rateLimitBytes INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `media_groups` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `created` INTEGER NOT NULL, PRIMARY KEY(`id`))")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN groupId TEXT")
                db.execSQL("ALTER TABLE media_items ADD COLUMN groupId TEXT")
            }
        }
    }
}
