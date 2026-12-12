package app.mediacollector.android.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import app.mediacollector.android.engine.MediaInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit

data class SavedFile(val uri: String, val name: String, val location: String, val bytes: Long)

class MediaStorage(private val context: Context) {
    private val resolver = context.contentResolver
    private val folderLock = Mutex()
    private val client = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS).callTimeout(16, TimeUnit.SECONDS).build()

    fun work(id: String) = File(context.filesDir, "jobs/$id")

    suspend fun videoName(uri: Uri): String = withContext(Dispatchers.IO) {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.take(200) else null
        }.orEmpty().ifBlank { "本地视频.mp4" }
    }

    suspend fun copyVideo(uri: Uri, target: File) = withContext(Dispatchers.IO) {
        val input = resolver.openInputStream(uri) ?: error("无法打开所选视频。")
        input.use { source ->
            target.outputStream().use { output ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    ensureActive()
                    val count = source.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
        check(target.length() > 0) { "所选视频文件为空。" }
    }

    suspend fun preview(media: MediaInfo, proxy: String): String = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "previews/${media.thumbnail.hashCode()}").apply { mkdirs() }
        cover(media.thumbnail, dir, proxy)?.path.orEmpty()
    }

    suspend fun freeSpace(): Long = withContext(Dispatchers.IO) { StatFs(context.filesDir.path).availableBytes }

    fun rememberTree(uri: Uri) {
        val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        resolver.takePersistableUriPermission(uri, flags)
    }

    suspend fun cover(url: String, dir: File, proxy: String): File? = withContext(Dispatchers.IO) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return@withContext null
        val file = File(dir, "cover.jpg")
        if (file.isFile && file.length() > 0) return@withContext file
        try {
            val target = if (proxy.isBlank()) client else {
                val uri = URI(proxy)
                val type = if (uri.scheme.equals("socks5", true)) Proxy.Type.SOCKS else Proxy.Type.HTTP
                client.newBuilder().proxy(Proxy(type, InetSocketAddress(uri.host, uri.port))).build()
            }
            target.newCall(Request.Builder().url(url).build()).execute().use { response ->
                val body = response.body ?: return@withContext null
                if (!response.isSuccessful || body.contentLength() > COVER_LIMIT) return@withContext null
                val source = body.source()
                source.request(COVER_LIMIT + 1)
                if (source.buffer.size > COVER_LIMIT) return@withContext null
                val bytes = source.buffer.readByteArray()
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (options.outWidth <= 0 || options.outHeight <= 0) return@withContext null
                options.inSampleSize = 1
                while (maxOf(options.outHeight, options.outWidth) / options.inSampleSize > 900) options.inSampleSize *= 2
                options.inJustDecodeBounds = false
                val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return@withContext null
                try { file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 87, it)) } }
                finally { image.recycle() }
                file
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    suspend fun save(
        source: File, media: MediaInfo, tree: String,
        onCreated: suspend (Uri) -> Unit = {}, stillWanted: () -> Unit = {}
    ): SavedFile = withContext(Dispatchers.IO) {
        val mime = mimeType(source.extension)
        val type = if (source.extension == "mp4") "Video" else "Audio"
        val name = fileName(media, source.extension)
        val relative = "${Environment.DIRECTORY_DOWNLOADS}/MediaCollector/$type/${media.platform}/"
        val uri = (if (tree.isBlank()) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } else folderLock.withLock {
            val treeUri = Uri.parse(tree)
            val start = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
            val dir = ensureDirectory(treeUri, ensureDirectory(treeUri, start, type), media.platform)
            DocumentsContract.createDocument(resolver, dir, mime, name)
        }) ?: error("无法创建文件，请检查保存目录权限或可用空间。")
        try {
            onCreated(uri)
            val output = resolver.openOutputStream(uri, "w") ?: error("无法打开保存位置。")
            output.use { sink ->
                source.inputStream().use { input ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        ensureActive()
                        stillWanted()
                        val count = input.read(buffer)
                        if (count < 0) break
                        sink.write(buffer, 0, count)
                    }
                }
            }
            if (tree.isBlank()) {
                val visible = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                check(resolver.update(uri, visible, null, null) == 1) { "无法发布保存的文件。" }
            }
            val display = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
            SavedFile(uri.toString(), display, if (tree.isBlank()) relative else "${treeLabel(tree)}/$type/${media.platform}/", source.length())
        } catch (failure: Throwable) {
            runCatching { remove(uri) }
            throw failure
        }
    }

    fun treeLabel(tree: String): String = if (tree.isBlank()) "Download/MediaCollector" else {
        runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(tree)).substringAfter(':') }
            .getOrDefault("所选目录").ifBlank { "所选目录" }
    }

    fun remove(uri: Uri): Boolean = if (DocumentsContract.isDocumentUri(context, uri))
        DocumentsContract.deleteDocument(resolver, uri) else resolver.delete(uri, null, null) > 0

    private fun ensureDirectory(tree: Uri, parent: Uri, name: String): Uri {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        val fields = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        resolver.query(children, fields, null, null, null)?.use {
            while (it.moveToNext()) if (it.getString(1) == name && it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR)
                return DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
        }
        return DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name)
            ?: error("无法在所选目录创建子文件夹。")
    }

    companion object {
        private const val COVER_LIMIT = 3L * 1024 * 1024

        fun mimeType(extension: String) = when (extension) {
            "mp4" -> "video/mp4"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            else -> "application/octet-stream"
        }

        fun fileName(info: MediaInfo, ext: String): String {
            fun clean(value: String, max: Int) = value.replace(Regex("[\\p{Cc}\\\\/:*?\"<>|]"), " ")
                .replace(Regex("\\s+"), " ").trim(' ', '.').take(max).trimEnd(' ', '.')
            val parts = listOf(clean(info.title, 45).ifBlank { "Media" }, clean(info.author, 18), clean(info.id, 14))
            return "${parts.filter(String::isNotBlank).joinToString(" - ")}.$ext"
        }
    }
}
