package com.github.tor1ant.govnach.archive

import com.github.tor1ant.govnach.ui.media.FileKind
import com.github.tor1ant.govnach.ui.media.MediaPaths
import com.github.tor1ant.govnach.ui.media.kind
import com.github.tor1ant.govnach.ui.media.numberedDownloadName
import com.github.tor1ant.govnach.ui.media.sanitizeDownloadFileName
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.openapitools.client.models.FileModel
import org.openapitools.client.models.Post
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Сохранение и открытие архивов тредов.
 *
 * Архив — обычный zip: thread.json с манифестом (посты и карта медиа) плюс байты
 * исходников в media/ и превью в thumbs/. Медиа качается тем же авторизованным
 * клиентом, что и превью в треде, поэтому в архив попадают и файлы закрытых разделов.
 * Если отдельный файл скачать не удалось, тред всё равно сохраняется, а в манифесте
 * для него остаются null-ссылки — при просмотре такой файл помечается отсутствующим.
 *
 * Открытие архива распаковывает медиа в кэш и подменяет пути файлов на локальные
 * file:-адреса, так что просмотр не ходит в сеть.
 */
class ThreadArchiver(
    private val http: HttpClient,
    private val store: ThreadArchiveStore
) {
    /** Папка, куда сохраняются архивы и откуда их выбирают. */
    fun archiveDirectory(): File = store.archiveDirectory()

    /**
     * Собирает тред в zip и кладёт его в папку архивов. [onProgress] вызывается
     * по мере скачивания файлов (число обработанных файлов из общего количества).
     */
    suspend fun saveThread(
        manifest: ThreadArchiveManifest,
        onProgress: (downloadedFiles: Int, totalFiles: Int) -> Unit = { _, _ -> }
    ): ThreadArchiveSaveResult = withContext(Dispatchers.IO) {
        if (manifest.posts.isEmpty()) {
            return@withContext ThreadArchiveSaveResult.Failed("В треде нет постов для сохранения")
        }

        val directory = store.archiveDirectory()
        if (!directory.exists() && !directory.mkdirs()) {
            return@withContext ThreadArchiveSaveResult.Failed(
                "Не удалось создать папку архивов тредов: ${directory.absolutePath}"
            )
        }
        if (!directory.isDirectory) {
            return@withContext ThreadArchiveSaveResult.Failed(
                "Папка архивов тредов недоступна: ${directory.absolutePath}"
            )
        }

        val temp = try {
            File.createTempFile("govnach-thread-", ".part", directory)
        } catch (e: IOException) {
            return@withContext ThreadArchiveSaveResult.Failed(
                "Не удалось создать архив в папке: ${e.message ?: "нет доступа"}"
            )
        }
        val downloadsDir = File(store.cacheDirectory(), "downloads")
        downloadsDir.mkdirs()
        downloadsDir.listFiles()?.forEach { if (it.isFile) it.delete() }

        var succeeded = false
        try {
            val totalFiles = countMediaDownloads(manifest.posts)
            val media = mutableListOf<ArchivedMedia>()
            var savedFiles = 0
            var failedFiles = 0
            var progress = 0
            onProgress(0, totalFiles)

            ZipOutputStream(BufferedOutputStream(FileOutputStream(temp))).use { zip ->
                for (post in manifest.posts) {
                    val files = post.files.orEmpty()
                    for ((index, file) in files.withIndex()) {
                        val originalUrl = MediaPaths.src(file)
                        val thumbnailUrl = MediaPaths.thumbnail(file)
                        val sameSource = originalUrl.isNotEmpty() && originalUrl == thumbnailUrl
                        var originalEntry: String? = null
                        var thumbnailEntry: String? = null

                        if (originalUrl.isNotEmpty()) {
                            val entry = mediaEntryName(THREAD_ARCHIVE_MEDIA_DIR, post.num, index, file)
                            if (downloadIntoZip(zip, entry, originalUrl, downloadsDir)) {
                                originalEntry = entry
                                savedFiles++
                            } else {
                                failedFiles++
                            }
                            progress++
                            onProgress(progress, totalFiles)
                        }

                        if (thumbnailUrl.isNotEmpty()) {
                            if (sameSource) {
                                // У мелких картинок thumbnail совпадает с исходником: не качаем дважды.
                                thumbnailEntry = originalEntry
                            } else {
                                val entry = mediaEntryName(THREAD_ARCHIVE_THUMBS_DIR, post.num, index, file)
                                if (downloadIntoZip(zip, entry, thumbnailUrl, downloadsDir)) {
                                    thumbnailEntry = entry
                                    savedFiles++
                                } else {
                                    failedFiles++
                                }
                                progress++
                                onProgress(progress, totalFiles)
                            }
                        }

                        media += ArchivedMedia(post.num, index, originalEntry, thumbnailEntry)
                    }
                }

                val completed = manifest.copy(format = THREAD_ARCHIVE_FORMAT, media = media)
                // Автономная HTML-страница: архив можно открыть в браузере и без приложения.
                zip.putNextEntry(ZipEntry(THREAD_ARCHIVE_HTML_ENTRY))
                zip.write(buildThreadArchiveHtml(completed).toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(THREAD_ARCHIVE_MANIFEST_ENTRY))
                zip.write(
                    threadArchiveJson
                        .encodeToString(ThreadArchiveManifest.serializer(), completed)
                        .toByteArray()
                )
                zip.closeEntry()
            }

            val target = uniqueArchiveFile(directory, archiveFileName(manifest))
            if (!temp.renameTo(target)) {
                throw IOException("не удалось сохранить файл в папке архивов")
            }
            succeeded = true
            ThreadArchiveSaveResult.Saved(
                fileName = target.name,
                filePath = target.absolutePath,
                postCount = manifest.posts.size,
                savedFiles = savedFiles,
                failedFiles = failedFiles
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ThreadArchiveSaveResult.Failed("Не удалось сохранить тред: ${e.message ?: "ошибка записи"}")
        } finally {
            if (!succeeded) {
                withContext(NonCancellable) {
                    runCatching { temp.delete() }
                    downloadsDir.listFiles()?.forEach { runCatching { it.delete() } }
                }
            }
        }
    }

    /** Архивы из папки архивов, свежие сверху. Нечитаемые zip просто пропускаются. */
    suspend fun listArchives(): List<ThreadArchiveSummary> = withContext(Dispatchers.IO) {
        val directory = store.archiveDirectory()
        if (!directory.isDirectory) return@withContext emptyList()
        directory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(".$THREAD_ARCHIVE_EXTENSION", ignoreCase = true) }
            .mapNotNull { file -> runCatching { readSummary(file) }.getOrNull() }
            .sortedByDescending { it.savedAtMillis }
    }

    /**
     * Читает архив и распаковывает медиа в кэш. Посты возвращаются с локальными
     * file:-адресами; файлы, которых в архиве нет, перечислены в
     * [ArchivedThread.unavailableMedia].
     */
    suspend fun loadArchive(archivePath: String): ThreadArchiveLoadResult = withContext(Dispatchers.IO) {
        val file = File(archivePath)
        if (!file.isFile) {
            return@withContext ThreadArchiveLoadResult.Failed("Архив треда не найден: ${file.name}")
        }
        try {
            val cacheRoot = store.cacheDirectory()
            if (!cacheRoot.exists() && !cacheRoot.mkdirs()) {
                return@withContext ThreadArchiveLoadResult.Failed(
                    "Не удалось подготовить папку для просмотра архива"
                )
            }
            val target = File(cacheRoot, "archive-${archiveCacheKey(file)}")
            if (target.exists()) target.deleteRecursively()
            if (!target.mkdirs()) {
                return@withContext ThreadArchiveLoadResult.Failed(
                    "Не удалось подготовить папку для просмотра архива"
                )
            }
            // Оставляем в кэше только открытый сейчас архив: старые распаковки больше не нужны.
            cacheRoot.listFiles()?.forEach { sibling ->
                if (sibling != target && sibling.isDirectory && sibling.name.startsWith("archive-")) {
                    runCatching { sibling.deleteRecursively() }
                }
            }

            var manifest: ThreadArchiveManifest? = null
            val extracted = HashMap<String, File>()

            ZipInputStream(BufferedInputStream(file.inputStream())).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/')
                    if (!isSafeArchiveEntry(name)) continue
                    when {
                        name == THREAD_ARCHIVE_MANIFEST_ENTRY -> {
                            val bytes = zip.readEntryBytes(MAX_MANIFEST_BYTES)
                            if (bytes != null) {
                                manifest = runCatching {
                                    threadArchiveJson.decodeFromString(
                                        ThreadArchiveManifest.serializer(),
                                        bytes.decodeToString()
                                    )
                                }.getOrNull()
                            }
                        }

                        name.startsWith("$THREAD_ARCHIVE_MEDIA_DIR/") ||
                            name.startsWith("$THREAD_ARCHIVE_THUMBS_DIR/") ||
                            name == THREAD_ARCHIVE_HTML_ENTRY -> {
                            val out = File(target, name)
                            // Защита от zip-slip: распаковываем только внутрь папки кэша.
                            if (!out.canonicalPath.startsWith(target.canonicalPath + File.separator)) continue
                            out.parentFile?.mkdirs()
                            out.outputStream().use { output -> zip.copyTo(output) }
                            extracted[name] = out
                        }
                    }
                }
            }

            val parsed = manifest
                ?: return@withContext ThreadArchiveLoadResult.Failed(
                    "В архиве нет данных треда: файл повреждён или это не архив Govnach"
                )
            if (parsed.format > THREAD_ARCHIVE_FORMAT) {
                return@withContext ThreadArchiveLoadResult.Failed(
                    "Архив создан более новой версией приложения и не может быть открыт"
                )
            }

            val mediaByKey = parsed.media.associateBy { mediaKey(it.postNum, it.fileIndex) }
            val unavailable = mutableSetOf<String>()
            val posts = parsed.posts.map { post ->
                val files = post.files ?: return@map post
                val localFiles = files.mapIndexed { index, model ->
                    val key = mediaKey(post.num, index)
                    val entry = mediaByKey[key]
                    val original = entry?.originalEntry?.let { extracted[it] }?.takeIf { it.isFile }
                    val thumb = entry?.thumbnailEntry?.let { extracted[it] }?.takeIf { it.isFile }
                    val kind = model.kind()
                    // Для видео/аудио полноразмерный исходник обязателен; у картинок и
                    // стикеров при его отсутствии можно показать сохранённое превью.
                    val source = original ?: if (kind == FileKind.Image || kind == FileKind.Sticker) thumb else null
                    if (source == null) {
                        unavailable += key
                        model.copy(path = "", thumbnail = "")
                    } else {
                        model.copy(
                            path = source.toMediaUrl(),
                            thumbnail = (thumb ?: original ?: source).toMediaUrl()
                        )
                    }
                }
                post.copy(files = localFiles)
            }

            ThreadArchiveLoadResult.Loaded(
                ArchivedThread(
                    manifest = parsed,
                    posts = posts,
                    unavailableMedia = unavailable,
                    directory = target
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ThreadArchiveLoadResult.Failed("Не удалось открыть архив треда: ${e.message ?: "файл повреждён"}")
        }
    }

    /** Сколько запросов потребуется: исходник и превью, если это разные адреса. */
    private fun countMediaDownloads(posts: List<Post>): Int = posts.sumOf { post ->
        var count = 0
        for (file in post.files.orEmpty()) {
            val originalUrl = MediaPaths.src(file)
            val thumbnailUrl = MediaPaths.thumbnail(file)
            if (originalUrl.isNotEmpty()) count++
            if (thumbnailUrl.isNotEmpty() && thumbnailUrl != originalUrl) count++
        }
        count
    }

    private fun readSummary(file: File): ThreadArchiveSummary? {
        val manifest = readManifest(file) ?: return null
        return ThreadArchiveSummary(
            filePath = file.absolutePath,
            fileName = file.name,
            boardId = manifest.boardId,
            boardName = manifest.boardName,
            threadNum = manifest.threadNum,
            threadSubject = manifest.threadSubject,
            savedAtMillis = manifest.savedAtMillis,
            postCount = manifest.posts.size,
            sizeBytes = file.length()
        )
    }

    private fun readManifest(file: File): ThreadArchiveManifest? {
        ZipInputStream(BufferedInputStream(file.inputStream())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (entry.name.replace('\\', '/') == THREAD_ARCHIVE_MANIFEST_ENTRY) {
                    val bytes = zip.readEntryBytes(MAX_MANIFEST_BYTES) ?: return null
                    return runCatching {
                        threadArchiveJson.decodeFromString(
                            ThreadArchiveManifest.serializer(),
                            bytes.decodeToString()
                        )
                    }.getOrNull()
                }
            }
        }
        return null
    }

    /** Скачивает файл во временный файл в кэше; null — сеть/сервер/обрыв не дали байтов. */
    private suspend fun downloadToFile(url: String, downloadsDir: File): File? {
        val temp = try {
            File.createTempFile("govnach-media-", ".part", downloadsDir)
        } catch (e: Exception) {
            return null
        }
        var ok = false
        try {
            http.prepareGet(url).execute { response ->
                val status = response.status.value
                if (status !in 200..299) return@execute

                val total = response.contentLength()?.takeIf { it > 0 }
                val contentEncoding = response.headers[HttpHeaders.ContentEncoding]
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(BUFFER_BYTES)
                var downloaded = 0L

                temp.outputStream().use { output ->
                    while (true) {
                        val read = channel.readAvailable(buffer, 0, buffer.size)
                        if (read == -1) break
                        if (read > 0) {
                            output.write(buffer, 0, read)
                            downloaded += read
                        }
                    }
                }

                // Обрыв и пустой ответ не считаем сохранённым файлом.
                ok = downloaded > 0 &&
                    !(total != null && contentEncoding == null && downloaded < total)
            }
        } catch (e: CancellationException) {
            temp.delete()
            throw e
        } catch (e: Exception) {
            // Сеть подвела — файл не сохраняем, но тред сохраняем целиком.
        }
        if (!ok) {
            temp.delete()
            return null
        }
        return temp
    }

    private suspend fun downloadIntoZip(
        zip: ZipOutputStream,
        entryName: String,
        url: String,
        downloadsDir: File
    ): Boolean {
        val downloaded = downloadToFile(url, downloadsDir) ?: return false
        try {
            zip.putNextEntry(ZipEntry(entryName))
            downloaded.inputStream().use { input -> input.copyTo(zip) }
            zip.closeEntry()
            return true
        } finally {
            downloaded.delete()
        }
    }

    private fun mediaEntryName(directory: String, postNum: Int, index: Int, file: FileModel): String {
        val rawName = file.name.ifBlank { file.fullname }.ifBlank { file.displayname }.ifBlank { "file" }
        val safe = sanitizeDownloadFileName(rawName)
        return "$directory/${postNum}_${index}_$safe"
    }

    private fun archiveFileName(manifest: ThreadArchiveManifest): String {
        val parts = mutableListOf(
            sanitizeDownloadFileName(manifest.boardId.ifBlank { "board" }),
            manifest.threadNum.toString()
        )
        val subject = manifest.threadSubject.trim()
        if (subject.isNotEmpty()) parts += sanitizeDownloadFileName(subject).take(60).trimEnd('.')
        return parts.joinToString("_") + ".$THREAD_ARCHIVE_EXTENSION"
    }

    /** Свободное имя архива: повторное сохранение того же треда не перетирает прежний. */
    private fun uniqueArchiveFile(directory: File, desiredName: String): File {
        var index = 0
        while (true) {
            val candidate = File(directory, numberedDownloadName(desiredName, index))
            if (!candidate.exists()) return candidate
            index++
        }
    }

    private fun archiveCacheKey(file: File): String {
        val nameHash = file.name.hashCode().toUInt().toString(16)
        return "$nameHash-${file.length()}-${file.lastModified()}"
    }

    private fun isSafeArchiveEntry(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("/") || name.contains(':')) return false
        val parts = name.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    private fun InputStream.readEntryBytes(limit: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = read(buffer)
            if (read == -1) break
            if (read > 0) {
                total += read
                if (total > limit) return null
                out.write(buffer, 0, read)
            }
        }
        return out.toByteArray()
    }

    private companion object {
        const val BUFFER_BYTES = 64 * 1024
        const val MAX_MANIFEST_BYTES = 64 * 1024 * 1024
    }
}
