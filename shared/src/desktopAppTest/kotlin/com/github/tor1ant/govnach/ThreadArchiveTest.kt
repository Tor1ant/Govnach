package com.github.tor1ant.govnach

import com.github.tor1ant.govnach.archive.ThreadArchiveLoadResult
import com.github.tor1ant.govnach.archive.ThreadArchiveManifest
import com.github.tor1ant.govnach.archive.ThreadArchiveSaveResult
import com.github.tor1ant.govnach.archive.ThreadArchiveStore
import com.github.tor1ant.govnach.archive.ThreadArchiver
import com.github.tor1ant.govnach.archive.mediaKey
import com.github.tor1ant.govnach.archive.threadArchiveJson
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.openapitools.client.models.FileModel
import org.openapitools.client.models.Post
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Архивация тредов: тред собирается в zip с манифестом и медиа, повторное сохранение
 * не перетирает прежний архив, недоступный файл не отменяет сохранение, а открытый
 * архив показывает посты с локальными адресами и без сети.
 */
class ThreadArchiveTest {

    private val originalBytes = "original-image-bytes".encodeToByteArray()
    private val thumbBytes = "thumbnail-bytes".encodeToByteArray()

    @Test
    fun savesThreadWithMediaManifestAndOpensItOffline() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val requests = mutableListOf<String>()
        val http = mediaHttp(requests)
        try {
            val image = file("photo.jpg", thumbnail = "/b/thumb/1/photo.jpg")
            val audio = file("sound.mp3", type = 7).copy(thumbnail = "/b/src/1/sound.mp3")
            val posts = listOf(
                post(num = 12345, parent = 0, files = listOf(image), subject = "Тема треда"),
                post(num = 12346, parent = 12345, files = listOf(audio))
            )
            val archiver = ThreadArchiver(http, store)
            val progress = mutableListOf<Pair<Int, Int>>()

            val result = archiver.saveThread(manifest(posts)) { done, total -> progress += done to total }

            val saved = assertIs<ThreadArchiveSaveResult.Saved>(result)
            assertTrue(saved.fileName.endsWith(".zip"), saved.fileName)
            assertEquals(2, saved.postCount)
            assertEquals(0, saved.failedFiles)
            // image: исходник + превью; audio: thumbnail совпадает с исходником — один запрос.
            assertEquals(3, saved.savedFiles)
            assertTrue(File(saved.filePath).isFile)
            assertTrue(
                store.archiveDirectory().listFiles().orEmpty().none { it.name.endsWith(".part") },
                "временный .part не должен оставаться после сохранения"
            )
            assertEquals(3, progress.last().first)
            assertEquals(3, progress.last().second)
            assertTrue(requests.contains("https://2ch.hk/b/src/1/photo.jpg"))
            assertTrue(requests.contains("https://2ch.hk/b/thumb/1/photo.jpg"))
            assertTrue(requests.contains("https://2ch.hk/b/src/1/sound.mp3"))

            val list = archiver.listArchives()
            assertEquals(1, list.size)
            assertEquals("Тема треда", list.single().title)
            assertEquals(12345, list.single().threadNum)
            assertEquals(2, list.single().postCount)
            assertTrue(list.single().sizeBytes > 0L)

            requests.clear()
            val loaded = assertIs<ThreadArchiveLoadResult.Loaded>(archiver.loadArchive(saved.filePath)).thread
            assertEquals(2, loaded.posts.size)
            assertTrue(loaded.unavailableMedia.isEmpty())
            assertEquals("Тема треда", loaded.manifest.threadSubject)
            val htmlFile = loaded.htmlFile
            assertTrue(htmlFile != null && htmlFile.isFile, "в архиве должна быть HTML-страница для браузера")
            assertTrue(htmlFile!!.readText().contains("<!DOCTYPE html>"))

            val loadedImage = loaded.posts.first().files!!.single()
            assertTrue(loadedImage.path.startsWith("file:"), loadedImage.path)
            assertTrue(loadedImage.thumbnail.startsWith("file:"))
            assertTrue(File(java.net.URI(loadedImage.path)).isFile)
            assertEquals(originalBytes.toList(), File(java.net.URI(loadedImage.path)).readBytes().toList())
            assertEquals(thumbBytes.toList(), File(java.net.URI(loadedImage.thumbnail)).readBytes().toList())

            val loadedAudio = loaded.posts.last().files!!.single()
            assertTrue(loadedAudio.path.startsWith("file:"))
            assertEquals(loadedAudio.path, loadedAudio.thumbnail)
            assertEquals(originalBytes.toList(), File(java.net.URI(loadedAudio.path)).readBytes().toList())

            assertTrue(requests.isEmpty(), "открытие архива не должно ходить в сеть")
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun missingMediaDoesNotFailSaveAndIsReportedOnOpen() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val http = mediaHttp(mutableListOf())
        try {
            val missing = file("missing.jpg", thumbnail = "/b/src/1/missing.jpg")
            val present = file("present.jpg")
            val posts = listOf(
                post(num = 100, parent = 0, files = listOf(missing, present))
            )
            val archiver = ThreadArchiver(http, store)

            val saved = assertIs<ThreadArchiveSaveResult.Saved>(archiver.saveThread(manifest(posts)))
            assertEquals(1, saved.failedFiles)

            val loaded = assertIs<ThreadArchiveLoadResult.Loaded>(archiver.loadArchive(saved.filePath)).thread
            assertEquals(setOf(mediaKey(100, 0)), loaded.unavailableMedia)
            val files = loaded.posts.single().files!!
            assertEquals("", files[0].path)
            assertEquals("", files[0].thumbnail)
            assertTrue(files[1].path.startsWith("file:"))
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun archiveContainsStandaloneHtmlPageForBrowser() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val http = mediaHttp(mutableListOf())
        try {
            val image = file("photo.jpg", thumbnail = "/b/thumb/1/photo.jpg")
            val posts = listOf(
                post(num = 12345, parent = 0, files = listOf(image), subject = "Тема <треда>")
                    .copy(comment = "<b>ОП</b><br>>>12346 <script>alert(1)</script>"),
                post(num = 12346, parent = 12345)
                    .copy(comment = "Ответ https://example.com/x?a=1&b=2")
            )
            val archiver = ThreadArchiver(http, store)
            val saved = assertIs<ThreadArchiveSaveResult.Saved>(
                archiver.saveThread(manifest(posts).copy(threadSubject = "Тема <треда>"))
            )

            val html = ZipFile(saved.filePath).use { zip ->
                val entry = zip.getEntry("thread.html")
                assertTrue(entry != null, "в архиве должен быть thread.html")
                zip.getInputStream(entry!!).use { it.readBytes() }.decodeToString()
            }

            assertTrue(html.startsWith("<!DOCTYPE html>"), "страница должна быть полноценным HTML-документом")
            assertTrue(html.contains("href='media/"), "ссылка на исходник относительная")
            assertTrue(html.contains("src='thumbs/"), "превью берётся из архива")
            assertTrue(html.contains("href='#post-12346'"), "кросспост ведёт на пост внутри страницы")
            assertTrue(html.contains("https://example.com/x?a=1&amp;b=2"), "URL экранирован и остался ссылкой")
            assertTrue(html.contains("Тема &lt;треда&gt;"), "заголовок экранирован")
            assertFalse(html.contains("<script>"), "разметка комментария не должна попадать в страницу как есть")
            assertTrue(html.contains("alert(1)"), "текст комментария при этом сохраняется")
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun repeatedSaveGetsFreeNameWithoutOverwriting() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val http = mediaHttp(mutableListOf())
        try {
            val archiver = ThreadArchiver(http, store)
            val manifest = manifest(listOf(post(num = 777, parent = 0)))

            val first = assertIs<ThreadArchiveSaveResult.Saved>(archiver.saveThread(manifest))
            val second = assertIs<ThreadArchiveSaveResult.Saved>(archiver.saveThread(manifest))

            assertNotEquals(first.fileName, second.fileName)
            assertTrue(File(first.filePath).isFile)
            assertTrue(File(second.filePath).isFile)
            assertEquals(2, archiver.listArchives().size)
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun brokenArchiveIsSkippedInListAndEmptyThreadIsNotSaved() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val http = mediaHttp(mutableListOf())
        try {
            store.archiveDirectory().mkdirs()
            File(store.archiveDirectory(), "broken.zip").writeText("not a zip")
            val archiver = ThreadArchiver(http, store)

            assertTrue(archiver.listArchives().isEmpty())

            val failed = assertIs<ThreadArchiveSaveResult.Failed>(
                archiver.saveThread(manifest(emptyList()))
            )
            assertTrue(failed.message.contains("нет постов"), failed.message)
            assertFalse(
                store.archiveDirectory().listFiles().orEmpty().any { it.name != "broken.zip" },
                "неудачное сохранение не должно оставлять файлов"
            )
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun zipSlipEntriesAreIgnoredAndFutureFormatIsRejected() = runBlocking {
        val root = createTempDirectory().toFile()
        val store = TempStore(root)
        val http = mediaHttp(mutableListOf())
        try {
            store.archiveDirectory().mkdirs()
            val archive = File(store.archiveDirectory(), "manual.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("thread.json"))
                zip.write(
                    threadArchiveJson
                        .encodeToString(ThreadArchiveManifest.serializer(), manifest(listOf(post(1, 0))))
                        .toByteArray()
                )
                zip.closeEntry()
                // Вредоносный путь: при распаковке без проверки он вышел бы из папки кэша.
                zip.putNextEntry(ZipEntry("media/../../evil.txt"))
                zip.write("evil".toByteArray())
                zip.closeEntry()
            }
            val archiver = ThreadArchiver(http, store)

            val loaded = assertIs<ThreadArchiveLoadResult.Loaded>(archiver.loadArchive(archive.absolutePath)).thread
            assertEquals(1, loaded.posts.size)
            assertFalse(File(store.cacheDirectory(), "evil.txt").exists(), "zip-slip не должен писать в кэш")
            assertFalse(File(root, "evil.txt").exists(), "zip-slip не должен писать наружу")

            val future = File(store.archiveDirectory(), "future.zip")
            ZipOutputStream(future.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("thread.json"))
                val manifest = manifest(listOf(post(1, 0))).copy(format = 999)
                zip.write(
                    threadArchiveJson
                        .encodeToString(ThreadArchiveManifest.serializer(), manifest)
                        .toByteArray()
                )
                zip.closeEntry()
            }
            val failed = assertIs<ThreadArchiveLoadResult.Failed>(archiver.loadArchive(future.absolutePath))
            assertTrue(failed.message.contains("более новой"), failed.message)
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    private fun mediaHttp(requests: MutableList<String>): HttpClient = HttpClient(MockEngine { request ->
        requests += request.url.toString()
        val path = request.url.encodedPath
        when {
            path.contains("missing") -> respond(
                content = "not found",
                status = HttpStatusCode.NotFound,
                headers = headersOf(HttpHeaders.ContentType, "text/plain")
            )

            path.contains("/thumb/") -> respond(
                content = thumbBytes,
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("image/jpeg"),
                    HttpHeaders.ContentLength to listOf(thumbBytes.size.toString())
                )
            )

            else -> respond(
                content = originalBytes,
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("application/octet-stream"),
                    HttpHeaders.ContentLength to listOf(originalBytes.size.toString())
                )
            )
        }
    })

    private fun manifest(posts: List<Post>) = ThreadArchiveManifest(
        boardId = "b",
        boardName = "Бред",
        threadNum = 12345,
        threadSubject = "Тема треда",
        savedAtMillis = 1_700_000_000_000L,
        posts = posts
    )

    private fun post(num: Int, parent: Int, files: List<FileModel> = emptyList(), subject: String? = null) = Post(
        num = num,
        parent = parent,
        board = "b",
        timestamp = 1_700_000_000,
        lasthit = 1_700_000_001,
        date = "01/01/26",
        comment = "post $num",
        views = 0,
        sticky = 0,
        endless = 0,
        closed = 0,
        banned = 0,
        op = if (parent == 0) 1 else 0,
        subject = subject,
        files = files
    )

    private fun file(name: String, type: Int = 1, thumbnail: String? = null) = FileModel(
        name = name,
        fullname = name,
        displayname = name,
        path = "/b/src/1/$name",
        thumbnail = thumbnail ?: "/b/thumb/1/$name",
        type = type,
        propertySize = 10,
        width = 100,
        height = 100,
        tnWidth = 50,
        tnHeight = 50
    )

    private class TempStore(private val root: File) : ThreadArchiveStore {
        override fun archiveDirectory(): File = File(root, "archives")
        override fun cacheDirectory(): File = File(root, "cache")
    }
}
