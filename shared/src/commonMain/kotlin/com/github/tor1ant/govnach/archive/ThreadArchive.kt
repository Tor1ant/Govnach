package com.github.tor1ant.govnach.archive

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.openapitools.client.models.Post
import java.io.File

/** Версия формата архива треда: при изменении манифеста старые архивы должны оставаться читаемыми. */
const val THREAD_ARCHIVE_FORMAT = 1

/** Расширение файла архива. Внутри — обычный zip: манифест thread.json и папки media/thumbs. */
const val THREAD_ARCHIVE_EXTENSION = "zip"

/** Имя файла манифеста внутри zip-архива треда. */
const val THREAD_ARCHIVE_MANIFEST_ENTRY = "thread.json"

const val THREAD_ARCHIVE_MEDIA_DIR = "media"
const val THREAD_ARCHIVE_THUMBS_DIR = "thumbs"

/** JSON архива: читающий должен переживать поля из будущих версий приложения. */
val threadArchiveJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

/**
 * Манифест архива треда: всё, что нужно, чтобы показать тред без сети.
 *
 * [posts] — посты в исходном виде (пути файлов остаются серверными), а [media]
 * говорит, где внутри архива лежат байты каждого файла. Так метаданные поста
 * (имя, размер, размеры превью) сохраняются полностью, а привязка к архиву
 * не зависит от того, как выглядели серверные пути при сохранении.
 */
@Serializable
data class ThreadArchiveManifest(
    val format: Int = THREAD_ARCHIVE_FORMAT,
    val boardId: String,
    val boardName: String = "",
    val threadNum: Int,
    val threadSubject: String = "",
    val savedAtMillis: Long = 0L,
    val posts: List<Post> = emptyList(),
    val media: List<ArchivedMedia> = emptyList()
)

/** Где в архиве лежат байты одного файла поста. null — файл скачать не удалось. */
@Serializable
data class ArchivedMedia(
    val postNum: Int,
    val fileIndex: Int,
    val originalEntry: String? = null,
    val thumbnailEntry: String? = null
)

/** Ключ файла поста: номер поста плюс порядковый номер файла в посте. */
fun mediaKey(postNum: Int, fileIndex: Int): String = "$postNum:$fileIndex"

/** Локальный адрес для уже распакованного файла архива: им пользуются загрузчики медиа. */
fun File.toMediaUrl(): String = toURI().toString()

/** Короткая сводка архива для списка «сохранённые треды». */
data class ThreadArchiveSummary(
    val filePath: String,
    val fileName: String,
    val boardId: String,
    val boardName: String,
    val threadNum: Int,
    val threadSubject: String,
    val savedAtMillis: Long,
    val postCount: Int,
    val sizeBytes: Long
) {
    val title: String
        get() = threadSubject.ifBlank { "Тред /$boardId/$threadNum" }
}

/** Что получилось после сохранения треда. [failedFiles] — файлы, которые скачать не удалось. */
sealed interface ThreadArchiveSaveResult {
    data class Saved(
        val fileName: String,
        val filePath: String,
        val postCount: Int,
        val savedFiles: Int,
        val failedFiles: Int
    ) : ThreadArchiveSaveResult

    data class Failed(val message: String) : ThreadArchiveSaveResult
}

/**
 * Распакованный архив, готовый к показу: [posts] содержат уже локальные адреса медиа,
 * а [unavailableMedia] перечисляет файлы, которых в архиве нет (ключи [mediaKey]).
 */
data class ArchivedThread(
    val manifest: ThreadArchiveManifest,
    val posts: List<Post>,
    val unavailableMedia: Set<String> = emptySet(),
    val directory: File? = null
) {
    val postCount: Int get() = posts.size

    /** HTML-страница треда для браузера, если она есть в архиве. */
    val htmlFile: File?
        get() = directory?.let { dir -> File(dir, THREAD_ARCHIVE_HTML_ENTRY).takeIf { it.isFile } }
}

sealed interface ThreadArchiveLoadResult {
    data class Loaded(val thread: ArchivedThread) : ThreadArchiveLoadResult
    data class Failed(val message: String) : ThreadArchiveLoadResult
}
