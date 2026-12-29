package com.mangalume.reader.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mangalume.reader.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** Parses a GitHub asset digest (`sha256:<64 hex>`) into lowercase hex, or null if malformed/absent. */
internal fun parseSha256Digest(raw: String?): String? {
    val clean = raw?.trim()?.lowercase(Locale.ROOT)?.removePrefix("sha256:") ?: return null
    return clean.takeIf { value ->
        value.length == 64 && value.all { c -> c in '0'..'9' || c in 'a'..'f' }
    }
}

/** SHA-256 of [file] as lowercase hex, or null on I/O errors. */
internal fun sha256Hex(file: File): String? = try {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read > 0) digest.update(buffer, 0, read)
        }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
} catch (_: Throwable) {
    null
}

/** Metadata of the latest GitHub release of MangaLume. */
data class UpdateInfo(
    val version: String,
    val tag: String,
    val name: String,
    val notes: String,
    val apkUrl: String,
    val sizeBytes: Long,
    val htmlUrl: String,
    /** GitHub asset digest, e.g. `sha256:…` (empty when the API did not provide one). */
    val digest: String = "",
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val currentVersion: String) : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float?) : UpdateState
    data class Ready(val info: UpdateInfo, val file: File) : UpdateState
    data class Error(val message: String, val info: UpdateInfo? = null) : UpdateState
}

/**
 * In-app updater backed by the public GitHub releases of [REPO].
 *
 * - [check] asks `releases/latest` and compares numeric version parts with [BuildConfig.VERSION_NAME].
 * - [download] streams the APK asset into `cacheDir/updates` (max [MAX_APK_BYTES]).
 * - [install] hands the cached APK to the system package installer through a [FileProvider].
 *
 * None of the public methods crash the caller: [check] returns [UpdateState.Error],
 * [download] and [install] throw [IOException] with a Russian, user-readable message.
 */
class UpdateManager(
    context: Context,
    private val client: OkHttpClient,
    private val json: Json,
) {
    private val appContext: Context = context.applicationContext

    // ------------------------------------------------------------------ check

    /** Checks GitHub for a newer release. Never throws (except coroutine cancellation). */
    suspend fun check(): UpdateState = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", userAgent())
                .build()
            // The shared image client has a long 45s call timeout; give the API call its own budget.
            val apiClient = client.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
            apiClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@use UpdateState.Error(httpErrorMessage(response.code))
                }
                val text = response.body.string()
                val info = try {
                    parseRelease(text)
                } catch (c: CancellationException) {
                    throw c
                } catch (_: Throwable) {
                    return@use UpdateState.Error("Не удалось разобрать ответ GitHub. Попробуйте позже.")
                }
                val current = BuildConfig.VERSION_NAME
                if (compareVersions(info.version, current) > 0) {
                    if (info.apkUrl.isBlank()) {
                        UpdateState.Error(
                            "Вышла версия ${info.version}, но в релизе нет APK-файла. Откройте релиз на GitHub.",
                            info,
                        )
                    } else {
                        UpdateState.Available(info)
                    }
                } else {
                    UpdateState.UpToDate(current)
                }
            }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            UpdateState.Error(friendlyNetworkError(t))
        }
    }

    // --------------------------------------------------------------- download

    /**
     * Downloads the release APK into `cacheDir/updates/MangaLume-<version>.apk`.
     * [onProgress] is invoked on the main thread with 0f..1f, or `null` when the total size is unknown.
     */
    suspend fun download(info: UpdateInfo, onProgress: (Float?) -> Unit): File = withContext(Dispatchers.IO) {
        val url = info.apkUrl.trim()
        if (url.isBlank()) {
            throw IOException("В релизе нет ссылки на APK-файл. Откройте релиз на GitHub.")
        }
        val parsedUrl = url.toHttpUrlOrNull()
        if (parsedUrl == null || !parsedUrl.isHttps || !parsedUrl.host.equals("github.com", ignoreCase = true)) {
            throw FriendlyIOException("Ссылка на обновление должна вести на GitHub по HTTPS.")
        }
        val expectedHash = parseSha256Digest(info.digest)
        val dir = File(appContext.cacheDir, UPDATES_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Не удалось подготовить папку для загрузки обновления.")
        }
        val safeVersion = info.version.replace(Regex("[^0-9A-Za-z._-]"), "_").ifBlank { "update" }
        val baseName = "MangaLume-$safeVersion"
        val target = File(dir, "$baseName.apk")
        val part = File(dir, "$baseName.apk.part")

        // Reuse a previously completed download only when it matches the release digest (or, if the API gave
        // no digest, a known non-zero size). A same-named file of unknown origin is never trusted.
        if (target.isFile && target.length() > 0L) {
            val reusable = if (expectedHash != null) {
                sha256Hex(target) == expectedHash
            } else {
                info.sizeBytes > 0L && target.length() == info.sizeBytes
            }
            if (reusable) {
                notifyProgress(onProgress, 1f)
                return@withContext target
            }
        }

        runCatching { if (part.exists()) part.delete() }
        runCatching { if (target.exists()) target.delete() }

        val downloadClient = client.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/octet-stream")
            .header("User-Agent", userAgent())
            .build()

        var lastReported = -1f
        var lastReportAt = 0L
        suspend fun report(progress: Float?) {
            val now = System.currentTimeMillis()
            val shouldReport = when {
                progress == null -> now - lastReportAt >= 250L
                progress >= 1f || lastReported < 0f -> true
                else -> progress - lastReported >= 0.005f || now - lastReportAt >= 120L
            }
            if (!shouldReport) return
            lastReported = progress ?: -1f
            lastReportAt = now
            notifyProgress(onProgress, progress)
        }

        try {
            downloadClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw FriendlyIOException(downloadHttpError(response.code))
                }
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > MAX_APK_BYTES || info.sizeBytes > MAX_APK_BYTES) {
                    throw FriendlyIOException(TOO_BIG_MESSAGE)
                }
                val declared = if (contentLength > 0L) contentLength else info.sizeBytes
                val expected = if (declared in 1..MAX_APK_BYTES) declared else -1L

                var downloaded = 0L
                if (expected > 0L) report(0f) else report(null)
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            downloaded += read
                            if (downloaded > MAX_APK_BYTES) throw FriendlyIOException(TOO_BIG_MESSAGE)
                            output.write(buffer, 0, read)
                            if (expected > 0L) {
                                report((downloaded.toFloat() / expected.toFloat()).coerceIn(0f, 1f))
                            } else {
                                report(null)
                            }
                        }
                        output.flush()
                    }
                }
                if (downloaded <= 0L) {
                    throw FriendlyIOException("GitHub вернул пустой файл обновления. Попробуйте ещё раз.")
                }
                if (expected > 0L && downloaded != expected) {
                    throw FriendlyIOException("Загрузка прервалась: получено $downloaded из $expected байт. Попробуйте ещё раз.")
                }
            }

            // Authenticity check: the APK must match the SHA-256 digest published in the GitHub release API.
            if (expectedHash != null) {
                val actualHash = sha256Hex(part)
                if (actualHash == null || !actualHash.equals(expectedHash, ignoreCase = true)) {
                    throw FriendlyIOException(
                        "Файл обновления повреждён или подменён (контрольная сумма SHA-256 не совпала). Попробуйте ещё раз."
                    )
                }
            }

            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                try {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                } catch (t: Throwable) {
                    target.delete()
                    throw FriendlyIOException("Не удалось сохранить скачанный APK на устройстве.")
                }
            }
            notifyProgress(onProgress, 1f)
            target
        } catch (c: CancellationException) {
            runCatching { if (part.exists()) part.delete() }
            throw c
        } catch (t: Throwable) {
            runCatching { if (part.exists()) part.delete() }
            if (t is FriendlyIOException) throw t
            throw IOException(friendlyDownloadError(t), t)
        }
    }

    // ---------------------------------------------------------------- install

    /** True when the user already allowed this app to install unknown packages. */
    fun canInstallPackages(): Boolean = appContext.packageManager.canRequestPackageInstalls()

    /** Opens the system screen where the user can allow "Install unknown apps" for MangaLume. */
    fun openInstallPermissionSettings(): Boolean = try {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * Starts the Android package installer for a previously [download]ed APK.
     * Throws [IOException] with a readable Russian message when the installer cannot be opened.
     */
    @Throws(IOException::class)
    fun install(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) {
            throw IOException("Файл обновления не найден. Скачайте его заново.")
        }
        return try {
            val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.updates", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME_TYPE)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (t: Throwable) {
            throw IOException(
                "Не удалось запустить установщик: ${t.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"}",
                t,
            )
        }
    }

    /** Opens the release page on GitHub in a browser. Only http(s) URLs are accepted. */
    fun openReleasePage(url: String): Boolean {
        val clean = url.trim()
        val target = if (clean.startsWith("https://", ignoreCase = true) || clean.startsWith("http://", ignoreCase = true)) {
            clean
        } else {
            RELEASES_PAGE_URL
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    // ---------------------------------------------------------------- parsing

    private fun parseRelease(text: String): UpdateInfo {
        val root = json.parseToJsonElement(text) as? JsonObject
            ?: throw IllegalArgumentException("Release payload is not a JSON object")
        val tag = root.string("tag_name")
        val name = root.string("name")
        val version = cleanVersion(tag).ifBlank { cleanVersion(name) }
        if (version.isBlank()) throw IllegalArgumentException("Release has no version in tag_name/name")
        val notes = root.string("body").trim()
        val htmlUrl = root.string("html_url").ifBlank { RELEASES_PAGE_URL }
        val assets = (root["assets"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        val apkAssets = assets.filter { it.string("name").endsWith(".apk", ignoreCase = true) }
        val chosen = apkAssets.firstOrNull { it.string("name").contains("MangaLume", ignoreCase = true) }
            ?: apkAssets.firstOrNull()
        return UpdateInfo(
            version = version,
            tag = tag.ifBlank { "v$version" },
            name = name.ifBlank { "MangaLume $version" },
            notes = notes,
            apkUrl = chosen?.string("browser_download_url").orEmpty(),
            sizeBytes = chosen?.long("size") ?: 0L,
            htmlUrl = htmlUrl,
            digest = chosen?.string("digest").orEmpty(),
        )
    }

    private fun userAgent(): String = "MangaLume/${BuildConfig.VERSION_NAME}"

    // ---------------------------------------------------------------- errors

    private fun httpErrorMessage(code: Int): String = when (code) {
        403, 429 -> "GitHub временно ограничил запросы (HTTP $code). Попробуйте позже."
        404 -> "Релизы MangaLume на GitHub не найдены (HTTP 404)."
        in 500..599 -> "Сервер GitHub временно недоступен (HTTP $code). Попробуйте позже."
        else -> "GitHub ответил ошибкой HTTP $code. Попробуйте позже."
    }

    private fun downloadHttpError(code: Int): String = when (code) {
        404 -> "Файл обновления не найден на GitHub (HTTP 404). Возможно, релиз был изменён."
        403, 429 -> "GitHub временно ограничил загрузку (HTTP $code). Попробуйте позже."
        in 500..599 -> "Сервер GitHub временно недоступен (HTTP $code). Попробуйте позже."
        else -> "Не удалось скачать обновление: GitHub ответил HTTP $code."
    }

    private fun friendlyNetworkError(t: Throwable): String = when (t) {
        is UnknownHostException -> "Нет подключения к интернету или GitHub недоступен."
        is SocketTimeoutException -> "GitHub не ответил вовремя. Проверьте подключение и повторите."
        is InterruptedIOException -> "GitHub не ответил вовремя. Проверьте подключение и повторите."
        is ConnectException -> "Не удалось подключиться к GitHub. Проверьте подключение к интернету."
        is SSLException -> "Не удалось установить защищённое соединение с GitHub."
        is IOException -> "Не удалось связаться с GitHub. Проверьте подключение к интернету и попробуйте ещё раз."
        else -> "Не удалось проверить обновления: ${t.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"}"
    }

    private fun friendlyDownloadError(t: Throwable): String = when (t) {
        is UnknownHostException -> "Нет подключения к интернету. Проверьте сеть и повторите загрузку."
        is SocketTimeoutException -> "Загрузка прервана: GitHub не ответил вовремя. Попробуйте ещё раз."
        is InterruptedIOException -> "Загрузка прервана: GitHub не ответил вовремя. Попробуйте ещё раз."
        is ConnectException -> "Не удалось подключиться к GitHub. Проверьте подключение к интернету."
        is SSLException -> "Ошибка защищённого соединения при загрузке обновления."
        is IOException -> "Не удалось скачать обновление. Проверьте подключение к интернету и попробуйте ещё раз."
        else -> "Не удалось скачать обновление: ${t.message?.takeIf { it.isNotBlank() } ?: "неизвестная ошибка"}"
    }

    private suspend fun notifyProgress(onProgress: (Float?) -> Unit, progress: Float?) {
        try {
            withContext(Dispatchers.Main.immediate) { onProgress(progress) }
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            // Progress reporting is best-effort and must never abort the download.
        }
    }

    /** IOException whose message is already user-readable Russian; rethrown as is. */
    private class FriendlyIOException(message: String) : IOException(message)

    companion object {
        const val REPO = "Chigan1337/mangalume"
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/Chigan1337/mangalume/releases/latest"
        const val RELEASES_PAGE_URL = "https://github.com/Chigan1337/mangalume/releases"
        const val UPDATES_DIR = "updates"
        const val MAX_APK_BYTES = 150L * 1024L * 1024L
        private const val BUFFER_SIZE = 16 * 1024
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val TOO_BIG_MESSAGE = "Файл обновления больше 150 МБ — загрузка отменена."
    }
}

private fun JsonObject.string(key: String): String =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

private fun JsonObject.long(key: String): Long =
    (this[key] as? JsonPrimitive)?.longOrNull ?: 0L

private fun cleanVersion(raw: String): String =
    raw.trim().removePrefix("v").removePrefix("V").trim()

private fun versionParts(value: String): List<Int> =
    cleanVersion(value)
        .split(Regex("[^0-9]+"))
        .filter { it.isNotEmpty() }
        .map { part -> part.take(9).toIntOrNull() ?: 0 }

/**
 * Compares semantic numeric version parts ("0.10.0" > "0.2.0", missing parts count as 0).
 * Returns 1 when [a] is newer, -1 when [b] is newer and 0 when equal.
 */
internal fun compareVersions(a: String, b: String): Int {
    val left = versionParts(a)
    val right = versionParts(b)
    val count = maxOf(left.size, right.size)
    for (i in 0 until count) {
        val x = left.getOrElse(i) { 0 }
        val y = right.getOrElse(i) { 0 }
        if (x != y) return if (x > y) 1 else -1
    }
    return 0
}
