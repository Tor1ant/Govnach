package com.github.tor1ant.govnach.ui.media

import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.HttpHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.openapitools.client.models.FileModel
import java.io.IOException

/**
 * Запрос на сохранение файла в «Загрузки». Имя уже очищено от путей и запрещённых
 * символов: платформе остаётся только выбрать свободное место и открыть поток.
 */
data class MediaDownloadRequest(
    val sourceUrl: String,
    val fileName: String,
    val mimeType: String
)

/** Куда в итоге лёг файл. [folderLabel] нужен только для сообщения пользователю. */
data class MediaDownloadLocation(
    val fileName: String,
    val folderLabel: String = "Загрузки"
)

/**
 * Открытый платформенный приёмник байтов. Сначала пишем во временное/скрытое место,
 * а [commit] делает файл видимым только после успешного завершения. [abort] вызывается
 * при ошибке, отмене или закрытии просмотрщика и не оставляет недокачанных файлов.
 */
interface MediaDownloadSession {
    suspend fun write(buffer: ByteArray, length: Int)
    suspend fun commit(): MediaDownloadLocation
    suspend fun abort()
}

interface MediaDownloadSaver {
    suspend fun open(request: MediaDownloadRequest): MediaDownloadSession
}

sealed interface MediaDownloadResult {
    data class Saved(val location: MediaDownloadLocation) : MediaDownloadResult
    data class Failed(val message: String) : MediaDownloadResult
}

/**
 * Скачивает исходный файл поста, а не превью, через клиент приложения. Он уже знает
 * ключ доступа и cookie закрытых разделов, поэтому фото и видео отдаются и из `/h/`,
 * `/ho/` и других закрытых досок. Байты идут потоком: большой ролик не держим в памяти.
 * [onProgress] вызывается в контексте вызывающей корутины, обычно на главном потоке.
 */
class MediaDownloader(
    private val http: HttpClient,
    private val saver: MediaDownloadSaver
) {
    suspend fun download(
        file: FileModel,
        onProgress: (downloadedBytes: Long, totalBytes: Long?) -> Unit = { _, _ -> }
    ): MediaDownloadResult {
        val url = file.absoluteUrl()
        if (url.isBlank()) return MediaDownloadResult.Failed("У файла нет адреса для скачивания")

        val fileName = downloadFileName(file)
        val request = MediaDownloadRequest(
            sourceUrl = url,
            fileName = fileName,
            mimeType = downloadMimeType(fileName)
        )

        return try {
            http.prepareGet(request.sourceUrl).execute { response ->
                val status = response.status.value
                if (status !in 200..299) {
                    return@execute MediaDownloadResult.Failed(httpDownloadErrorMessage(status))
                }

                val total = response.contentLength()?.takeIf { it > 0 }
                val session = saver.open(request)
                var committed = false

                try {
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var downloaded = 0L
                    val contentEncoding = response.headers[HttpHeaders.ContentEncoding]
                    onProgress(0L, total)

                    while (true) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read == -1) break
                        if (read > 0) {
                            session.write(buffer, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                    }

                    if (downloaded == 0L) {
                        MediaDownloadResult.Failed("Сервер вернул пустой файл")
                    } else if (total != null && contentEncoding == null && downloaded < total) {
                        MediaDownloadResult.Failed("Загрузка прервалась: файл скачан не полностью")
                    } else {
                        // Финализацию не прерываем на середине: иначе файл останется
                        // частично видимым или временная копия не будет убрана.
                        val location = withContext(NonCancellable) { session.commit() }
                        committed = true
                        MediaDownloadResult.Saved(location)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    MediaDownloadResult.Failed(transferFailureMessage(e))
                } finally {
                    if (!committed) {
                        withContext(NonCancellable) {
                            runCatching { session.abort() }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MediaDownloadResult.Failed(transferFailureMessage(e))
        }
    }
}

internal fun httpDownloadErrorMessage(status: Int): String = when (status) {
    401, 403 -> "Нет доступа к файлу"
    404 -> "Файл не найден на сервере"
    429 -> "Слишком много запросов. Попробуйте позже"
    500 -> "Сервер не отдал файл. Возможно, раздел закрыт или изменился"
    else -> "Сервер вернул ошибку $status"
}

private fun transferFailureMessage(error: Exception): String = when (error) {
    is IOException -> "Не удалось скачать файл: проверьте соединение и свободное место"
    else -> "Не удалось скачать файл"
}

/**
 * Имя исходника для сохранения. Берём настоящее серверное имя с расширением, а если
 * его нет — подставляем расширение из типа/пути, чтобы система понимала формат.
 */
internal fun downloadFileName(file: FileModel): String {
    val raw = file.name.ifBlank { file.fullname }
        .ifBlank { file.displayname }
        .ifBlank { file.path.substringBefore("?").substringAfterLast("/") }

    var name = sanitizeDownloadFileName(raw)
    if (!name.contains(".")) {
        val extension = extensionFor(file)
            ?: file.path.substringBefore("?").substringAfterLast("/").substringAfterLast(".", "")
                .lowercase()
                .filter { it in "abcdefghijklmnopqrstuvwxyz0123456789" }
        if (extension.isNotEmpty()) name = "$name.$extension"
    }
    return shortenDownloadFileName(name)
}

/**
 * Убирает путь и символы, недопустимые в имени файла на Windows/Android, чтобы
 * `../../evil.jpg` стал обычным `evil.jpg` внутри «Загрузок», а не путём наружу.
 */
internal fun sanitizeDownloadFileName(raw: String): String {
    val leaf = raw.substringAfterLast("/").substringAfterLast("\\").trim()
    val cleaned = buildString(leaf.length) {
        for (ch in leaf) {
            append(if (ch.code < 32 || ch in "<>:\"/\\|?*") "_" else ch)
        }
    }
        .trim()
        .trimEnd { it.code == 46 || it.code == 32 }

    val name = cleaned.ifEmpty { "media" }
    val stem = name.substringBefore(".").uppercase()
    val reserved = stem in WINDOWS_RESERVED_NAMES
    val safeName = if (reserved) "_$name" else name
    return shortenDownloadFileName(safeName)
}

private fun shortenDownloadFileName(name: String): String {
    if (name.length <= MAX_DOWNLOAD_FILE_NAME_LENGTH) return name
    val dot = name.lastIndexOf(".")
    val extension = if (dot > 0 && name.length - dot <= 16) name.substring(dot) else ""
    val base = if (extension.isEmpty()) name else name.substring(0, dot)
    val room = (MAX_DOWNLOAD_FILE_NAME_LENGTH - extension.length).coerceAtLeast(1)
    return base.take(room) + extension
}

private fun extensionFor(file: FileModel): String? = when (file.type) {
    1 -> "jpg"
    2 -> "png"
    3 -> "apng"
    4 -> "gif"
    5 -> "bmp"
    6 -> "webm"
    7 -> "mp3"
    8 -> "ogg"
    9 -> "webp"
    10 -> "mp4"
    100 -> "webp"
    else -> null
}

/** MIME-тип для MediaStore: по нему галерея и проводник узнают фото/видео. */
internal fun downloadMimeType(fileName: String): String =
    when (fileName.substringAfterLast(".", "").lowercase()) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "apng" -> "image/apng"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "webp" -> "image/webp"
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "ogg" -> "audio/ogg"
        "html", "htm" -> "text/html"
        else -> "application/octet-stream"
    }

internal fun numberedDownloadName(fileName: String, index: Int): String {
    if (index <= 0) return fileName
    val dot = fileName.lastIndexOf(".")
    return if (dot > 0) {
        "${fileName.substring(0, dot)} ($index)${fileName.substring(dot)}"
    } else {
        "$fileName ($index)"
    }
}

/** Свободное имя по тому же правилу, что Explorer/«Загрузки»: photo.jpg, photo (1).jpg, … */
internal fun uniqueDownloadName(fileName: String, isTaken: (String) -> Boolean): String {
    var index = 0
    while (true) {
        val candidate = numberedDownloadName(fileName, index)
        if (!isTaken(candidate)) return candidate
        index++
    }
}

private val WINDOWS_RESERVED_NAMES = setOf(
    "CON", "PRN", "AUX", "NUL",
    "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
    "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
)

private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
private const val MAX_DOWNLOAD_FILE_NAME_LENGTH = 180
