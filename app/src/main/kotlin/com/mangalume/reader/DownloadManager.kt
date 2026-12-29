package com.mangalume.reader

import android.content.Context
import com.mangalume.reader.data.DownloadManifest
import com.mangalume.reader.data.chapterDisplayTitle
import com.mangalume.reader.sources.ChapterDto
import com.mangalume.reader.sources.SourcesFacade
import com.mangalume.reader.sources.TitleDto
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

enum class DownloadStatus {
    QUEUED, DOWNLOADING, DONE, ERROR;

    val isActive: Boolean get() = this == QUEUED || this == DOWNLOADING
}

data class DownloadTask(
    val id: String,
    val titleKey: String,
    val sourceId: String,
    val titleName: String,
    val chapterKey: String,
    val chapterTitle: String,
    val chapterNumber: Float = -1f,
    val chapterIndex: Int = 0,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val pagesDone: Int = 0,
    val pagesTotal: Int = 0,
    val bytes: Long = 0L,
    val error: String? = null,
    val dir: String? = null,
    val createdAt: Long = 0L,
    val title: TitleDto? = null,
    val chapter: ChapterDto? = null,
) {
    val coverUrl: String? get() = title?.coverUrl ?: title?.largeCoverUrl
    val progress: Float
        get() = if (pagesTotal <= 0) 0f else (pagesDone.toFloat() / pagesTotal.toFloat()).coerceIn(0f, 1f)
}

/**
 * Offline chapter downloads into app-private storage:
 * filesDir/downloads/<source>/<chapter>/0001.img… + manifest.json
 */
class DownloadManager(
    context: Context,
    private val facade: SourcesFacade,
    private val scope: CoroutineScope,
    private val json: Json,
) {
    private val appContext = context.applicationContext
    private val downloadsRoot = File(appContext.filesDir, "downloads")

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    /** Limits parallel chapter downloads so a big queue does not open dozens of connections at once. */
    private val downloadPermits = Semaphore(MAX_CONCURRENT_DOWNLOADS)

    init {
        scope.launch { scanCompleted() }
    }

    // --------------------------------------------------------------- public

    fun enqueue(title: TitleDto, chapter: ChapterDto, chapterIndex: Int = 0) {
        val id = taskId(title.key, chapter.key)
        val existing = _tasks.value.firstOrNull { it.id == id }
        if (existing != null && (existing.status == DownloadStatus.DONE || existing.status.isActive)) return
        val task = DownloadTask(
            id = id,
            titleKey = title.key,
            sourceId = title.sourceId,
            titleName = title.title,
            chapterKey = chapter.key,
            chapterTitle = chapterDisplayTitle(chapter),
            chapterNumber = chapter.number,
            chapterIndex = chapterIndex,
            status = DownloadStatus.QUEUED,
            createdAt = System.currentTimeMillis(),
            title = title,
            chapter = chapter,
        )
        _tasks.update { list -> list.filter { it.id != id } + task }
        startJob(task)
    }

    fun retry(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.status != DownloadStatus.ERROR) return
        if (task.title == null || task.chapter == null) return
        val queued = task.copy(status = DownloadStatus.QUEUED, error = null, pagesDone = 0, pagesTotal = 0, bytes = 0L)
        updateTask(id) { queued }
        startJob(queued)
    }

    fun cancel(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        jobs.remove(id)?.cancel()
        _tasks.update { list -> list.filter { it.id != id } }
        if (task.status != DownloadStatus.DONE) {
            scope.launch(Dispatchers.IO) {
                runCatching { chapterDir(task.sourceId, task.chapterKey).deleteRecursively() }
            }
        }
    }

    fun delete(id: String) {
        val task = _tasks.value.firstOrNull { it.id == id }
        jobs.remove(id)?.cancel()
        _tasks.update { list -> list.filter { it.id != id } }
        if (task != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { chapterDir(task.sourceId, task.chapterKey).deleteRecursively() }
            }
        }
    }

    fun taskFor(titleKey: String, chapterKey: String): DownloadTask? =
        _tasks.value.firstOrNull { it.id == taskId(titleKey, chapterKey) }

    /** Returns absolute paths of downloaded page files when the chapter is fully available offline. */
    fun localPages(sourceId: String, chapterKey: String): List<String>? {
        if (chapterKey.isBlank() || sourceId.isBlank()) return null
        return try {
            val folder = chapterDir(sourceId, chapterKey)
            val manifestFile = File(folder, MANIFEST)
            if (!manifestFile.isFile) return null
            val manifest = json.decodeFromString(DownloadManifest.serializer(), manifestFile.readText())
            if (manifest.files.isEmpty()) return null
            val files = manifest.files.map { File(folder, it) }
            if (files.any { !it.isFile || it.length() <= 0L }) null else files.map { it.absolutePath }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            null
        }
    }

    fun isDownloaded(titleKey: String, chapterKey: String): Boolean {
        val t = taskFor(titleKey, chapterKey)
        return t != null && t.status == DownloadStatus.DONE
    }

    // ------------------------------------------------------------- internal

    private fun startJob(task: DownloadTask) {
        jobs[task.id]?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            val self = currentCoroutineContext()[Job]
            try {
                downloadPermits.withPermit { runDownload(task) }
            } catch (c: CancellationException) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    // Only clean up when no replacement job was started for the same task id: a quick
                    // "cancel -> enqueue again" must not let the old cancelled job delete the new folder.
                    val replaced = self != null && jobs[task.id]?.let { it !== self } == true
                    if (!replaced) {
                        runCatching { chapterDir(task.sourceId, task.chapterKey).deleteRecursively() }
                    }
                }
                throw c
            } catch (t: Throwable) {
                updateTask(task.id) {
                    it.copy(
                        status = DownloadStatus.ERROR,
                        error = t.message?.takeIf { m -> m.isNotBlank() } ?: "Ошибка загрузки",
                    )
                }
            } finally {
                if (self != null) jobs.remove(task.id, self)
            }
        }
        jobs[task.id] = job
    }

    private suspend fun runDownload(task: DownloadTask) {
        val title = task.title ?: throw IllegalStateException("Нет данных о тайтле")
        val chapter = task.chapter ?: throw IllegalStateException("Нет данных о главе")
        val folder = chapterDir(task.sourceId, task.chapterKey)
        withContext(Dispatchers.IO) {
            if (folder.exists()) folder.deleteRecursively()
            folder.mkdirs()
        }
        updateTask(task.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, pagesDone = 0, pagesTotal = 0, bytes = 0L, error = null)
        }

        val pages = withContext(Dispatchers.IO) { facade.pages(title.sourceId, chapter) }
        if (pages.isEmpty()) throw IllegalStateException("В главе нет страниц")
        updateTask(task.id) { it.copy(pagesTotal = pages.size) }

        val client = facade.imageHttpClient()
        val files = ArrayList<String>(pages.size)
        var totalBytes = 0L
        pages.forEachIndexed { index, page ->
            currentCoroutineContext().ensureActive()
            val url = withContext(Dispatchers.IO) { facade.pageUrl(title.sourceId, chapter, page) }
            if (url.isBlank()) throw IllegalStateException("Не удалось получить ссылку на страницу ${index + 1}")
            val bytes = withContext(Dispatchers.IO) { fetchBytes(client, url, title.publicUrl) }
            if (bytes.isEmpty()) throw IllegalStateException("Пустой файл страницы ${index + 1}")
            val name = String.format(Locale.US, "%04d.img", index + 1)
            withContext(Dispatchers.IO) {
                val tmp = File(folder, "$name.part")
                tmp.writeBytes(bytes)
                val dest = File(folder, name)
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
            }
            files.add(name)
            totalBytes += bytes.size.toLong()
            updateTask(task.id) { it.copy(pagesDone = index + 1, bytes = totalBytes) }
        }

        val manifest = DownloadManifest(
            version = 1,
            titleKey = title.key,
            titleName = title.title,
            sourceId = title.sourceId,
            sourceName = title.sourceName,
            chapterKey = chapter.key,
            chapterTitle = task.chapterTitle,
            chapterNumber = chapter.number,
            chapterIndex = task.chapterIndex,
            title = title,
            chapter = chapter,
            files = files,
            total = files.size,
            bytes = totalBytes,
            createdAt = task.createdAt,
        )
        withContext(Dispatchers.IO) {
            File(folder, MANIFEST).writeText(json.encodeToString(DownloadManifest.serializer(), manifest))
        }
        updateTask(task.id) {
            it.copy(
                status = DownloadStatus.DONE,
                pagesDone = files.size,
                pagesTotal = files.size,
                bytes = totalBytes,
                dir = folder.absolutePath,
                error = null,
            )
        }
    }

    private fun fetchBytes(client: OkHttpClient, url: String, referer: String?): ByteArray {
        val builder = Request.Builder()
            .url(url)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!referer.isNullOrBlank()) {
            runCatching { builder.header("Referer", referer) }
        }
        client.newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val body = response.body
            val declared = body.contentLength()
            if (declared > MAX_PAGE_BYTES) throw IllegalStateException("Слишком большой файл страницы")
            // Chunked responses report -1 as content length: enforce the cap while streaming too.
            val out = java.io.ByteArrayOutputStream(
                if (declared in 1..MAX_PAGE_BYTES) declared.toInt() else 32 * 1024
            )
            body.byteStream().use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > MAX_PAGE_BYTES) throw IllegalStateException("Слишком большой файл страницы")
                    out.write(buffer, 0, read)
                }
            }
            return out.toByteArray()
        }
    }

    private suspend fun scanCompleted() {
        val found = withContext(Dispatchers.IO) {
            val out = ArrayList<DownloadTask>()
            try {
                if (downloadsRoot.isDirectory) {
                    downloadsRoot.listFiles()?.forEach { sourceDir ->
                        if (!sourceDir.isDirectory) return@forEach
                        sourceDir.listFiles()?.forEach { chapterDir ->
                            if (!chapterDir.isDirectory) return@forEach
                            val manifestFile = File(chapterDir, MANIFEST)
                            if (!manifestFile.isFile || manifestFile.length() <= 0L || manifestFile.length() > MAX_MANIFEST_BYTES) return@forEach
                            try {
                                val m = json.decodeFromString(DownloadManifest.serializer(), manifestFile.readText())
                                if (m.files.isEmpty()) return@forEach
                                val files = m.files.map { File(chapterDir, it) }
                                if (files.any { !it.isFile || it.length() <= 0L }) return@forEach
                                val totalBytes = files.sumOf { it.length() }
                                out.add(
                                    DownloadTask(
                                        id = taskId(m.titleKey, m.chapterKey),
                                        titleKey = m.titleKey,
                                        sourceId = m.sourceId,
                                        titleName = m.titleName,
                                        chapterKey = m.chapterKey,
                                        chapterTitle = m.chapterTitle,
                                        chapterNumber = m.chapterNumber,
                                        chapterIndex = m.chapterIndex,
                                        status = DownloadStatus.DONE,
                                        pagesDone = m.files.size,
                                        pagesTotal = m.files.size,
                                        bytes = totalBytes,
                                        dir = chapterDir.absolutePath,
                                        createdAt = m.createdAt,
                                        title = m.title,
                                        chapter = m.chapter,
                                    )
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            out.sortedByDescending { it.createdAt }
        }
        _tasks.update { current ->
            val active = current.filter { it.status != DownloadStatus.DONE }
            val foundIds = found.map { it.id }.toSet()
            val keptDone = current.filter { it.status == DownloadStatus.DONE && it.id !in foundIds }
            (active + keptDone + found).sortedWith(
                compareBy<DownloadTask> { if (it.status == DownloadStatus.DONE) 1 else 0 }
                    .thenByDescending { it.createdAt }
            )
        }
    }

    private fun updateTask(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun chapterDir(sourceId: String, chapterKey: String): File =
        File(File(downloadsRoot, safeSegment(sourceId)), safeSegment(chapterKey))

    private fun safeSegment(value: String): String {
        val cleaned = value.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.').take(48).ifEmpty { "x" }
        val hash = value.hashCode().toUInt().toString(16)
        return "${cleaned}_$hash"
    }

    private fun taskId(titleKey: String, chapterKey: String): String = "$titleKey::$chapterKey"

    companion object {
        private const val MANIFEST = "manifest.json"
        private const val MAX_MANIFEST_BYTES = 512L * 1024L
        private const val MAX_PAGE_BYTES = 64L * 1024L * 1024L
        private const val MAX_CONCURRENT_DOWNLOADS = 3
    }
}
