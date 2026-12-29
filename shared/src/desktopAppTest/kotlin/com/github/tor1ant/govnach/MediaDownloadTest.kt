package com.github.tor1ant.govnach

import com.github.tor1ant.govnach.ui.media.DesktopMediaDownloadSaver
import com.github.tor1ant.govnach.ui.media.MediaDownloadLocation
import com.github.tor1ant.govnach.ui.media.MediaDownloadRequest
import com.github.tor1ant.govnach.ui.media.MediaDownloadResult
import com.github.tor1ant.govnach.ui.media.MediaDownloadSession
import com.github.tor1ant.govnach.ui.media.MediaDownloadSaver
import com.github.tor1ant.govnach.ui.media.MediaDownloader
import com.github.tor1ant.govnach.ui.media.downloadFileName
import com.github.tor1ant.govnach.ui.media.downloadMimeType
import com.github.tor1ant.govnach.ui.media.numberedDownloadName
import com.github.tor1ant.govnach.ui.media.sanitizeDownloadFileName
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import org.openapitools.client.models.FileModel
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Скачивание исходников в «Загрузки»: поток пишется в выбранную папку, ошибки не
 * оставляют файлов, совпадающие имена не перетираются, путь из имени не выходит
 * за пределы папки загрузок.
 */
class MediaDownloadTest {

    @Test
    fun imageIsSavedToDownloadsDirectory() = runBlocking {
        val dir = createTempDirectory().toFile()
        val payload = "image-bytes".encodeToByteArray()
        val requests = mutableListOf<String>()
        val http = HttpClient(MockEngine { request ->
            requests += request.url.toString()
            respond(
                content = payload,
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("image/jpeg"),
                    HttpHeaders.ContentLength to listOf(payload.size.toString())
                )
            )
        })
        try {
            val progress = mutableListOf<Pair<Long, Long?>>()
            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "photo.jpg"), onProgress = { downloaded, total ->
                    progress += downloaded to total
                })

            val saved = assertIs<MediaDownloadResult.Saved>(result)
            assertEquals("photo.jpg", saved.location.fileName)
            assertEquals("Загрузки", saved.location.folderLabel)
            val target = File(dir, "photo.jpg")
            assertTrue(target.isFile, "исходник должен лежать в папке загрузок")
            assertEquals(payload.toList(), target.readBytes().toList())
            assertEquals(listOf("https://2ch.hk/b/src/1/photo.jpg"), requests)
            assertEquals(0L to payload.size.toLong(), progress.first())
            assertEquals(payload.size.toLong() to payload.size.toLong(), progress.last())
            assertTrue(
                dir.listFiles().orEmpty().none { it.name.endsWith(".part") },
                "временный .part должен исчезнуть после commit"
            )
        } finally {
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun secondDownloadGetsFreeNameAndDoesNotOverwrite() = runBlocking {
        val dir = createTempDirectory().toFile()
        val payload = "new-video".encodeToByteArray()
        val http = HttpClient(MockEngine {
            respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "video/mp4"))
        })
        try {
            File(dir, "clip.mp4").writeText("old")
            File(dir, "clip (1).mp4").writeText("older")

            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "clip.mp4", type = 10))

            val saved = assertIs<MediaDownloadResult.Saved>(result)
            assertEquals("clip (2).mp4", saved.location.fileName)
            assertEquals("old", File(dir, "clip.mp4").readText())
            assertEquals("older", File(dir, "clip (1).mp4").readText())
            assertEquals(payload.toList(), File(dir, "clip (2).mp4").readBytes().toList())
        } finally {
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun pathInFileNameCannotEscapeDownloadsDirectory() = runBlocking {
        val root = createTempDirectory().toFile()
        val dir = File(root, "Downloads")
        val payload = "safe".encodeToByteArray()
        val http = HttpClient(MockEngine {
            respond(payload, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        })
        try {
            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "../../evil.jpg"))

            val saved = assertIs<MediaDownloadResult.Saved>(result)
            assertEquals("evil.jpg", saved.location.fileName)
            assertTrue(File(dir, "evil.jpg").isFile)
            assertFalse(File(root, "evil.jpg").exists(), "файл не должен выйти из папки загрузок")
            assertEquals(listOf("evil.jpg"), dir.listFiles().orEmpty().map { it.name })
        } finally {
            http.close()
            root.deleteRecursively()
        }
    }

    @Test
    fun httpErrorIsReportedAndLeavesNoFile() = runBlocking {
        val dir = createTempDirectory().toFile()
        val http = HttpClient(MockEngine {
            respond(
                content = "not found",
                status = HttpStatusCode.InternalServerError,
                headers = headersOf(HttpHeaders.ContentType, "text/html")
            )
        })
        try {
            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "closed.jpg"))

            val failed = assertIs<MediaDownloadResult.Failed>(result)
            assertTrue(failed.message.contains("HTTP") || failed.message.contains("Сервер"), failed.message)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun emptyResponseIsReportedAndLeavesNoFile() = runBlocking {
        val dir = createTempDirectory().toFile()
        val http = HttpClient(MockEngine {
            respond(ByteArray(0), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        })
        try {
            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "empty.jpg"))

            val failed = assertIs<MediaDownloadResult.Failed>(result)
            assertTrue(failed.message.contains("пустой"), failed.message)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun truncatedResponseIsReportedAndLeavesNoFile() = runBlocking {
        val dir = createTempDirectory().toFile()
        val http = HttpClient(MockEngine {
            respond(
                content = "abc".encodeToByteArray(),
                status = HttpStatusCode.OK,
                headers = headersOf(
                    HttpHeaders.ContentType to listOf("video/mp4"),
                    HttpHeaders.ContentLength to listOf("10")
                )
            )
        })
        try {
            val result = MediaDownloader(http, DesktopMediaDownloadSaver { dir })
                .download(file(name = "broken.mp4", type = 10))

            val failed = assertIs<MediaDownloadResult.Failed>(result)
            assertTrue(failed.message.contains("не полностью"), failed.message)
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun abortedSessionDeletesTemporaryPart() = runBlocking {
        val dir = createTempDirectory().toFile()
        try {
            val session = DesktopMediaDownloadSaver { dir }.open(
                MediaDownloadRequest(
                    sourceUrl = "https://2ch.hk/b/src/1/clip.mp4",
                    fileName = "clip.mp4",
                    mimeType = "video/mp4"
                )
            )
            session.write(byteArrayOf(1, 2, 3), 3)
            assertTrue(dir.listFiles().orEmpty().any { it.name.endsWith(".part") })

            session.abort()

            assertTrue(
                dir.listFiles().orEmpty().isEmpty(),
                "после отмены не должно остаться ни .part, ни готового файла"
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writeFailureAbortsSessionInsteadOfCommitting() = runBlocking {
        val http = HttpClient(MockEngine {
            respond("data".encodeToByteArray(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg"))
        })
        try {
            val saver = FailingSaver()
            val result = MediaDownloader(http, saver).download(file(name = "photo.jpg"))

            assertIs<MediaDownloadResult.Failed>(result)
            assertTrue(saver.aborted, "при ошибке записи сессия должна быть отменена")
            assertFalse(saver.committed, "частично записанный файл нельзя фиксировать")
        } finally {
            http.close()
        }
    }

    @Test
    fun fileNameAndMimeRulesAreSafe() {
        assertEquals("evil.jpg", sanitizeDownloadFileName("../../evil.jpg"))
        assertEquals("_CON.jpg", sanitizeDownloadFileName("CON.jpg"))
        assertEquals("a_b_c_.jpg", sanitizeDownloadFileName("a:b*c?.jpg"))
        assertEquals("media.txt", sanitizeDownloadFileName("media.txt"))
        assertEquals("clip.mp4", downloadFileName(file(name = "clip", type = 10, path = "/b/src/1/clip.mp4")))
        assertEquals("photo (1).jpg", numberedDownloadName("photo.jpg", 1))
        assertEquals("photo (2).jpg", numberedDownloadName("photo.jpg", 2))
        assertEquals("video/mp4", downloadMimeType("clip.MP4"))
        assertEquals("image/jpeg", downloadMimeType("photo.jpeg"))
        assertEquals("image/webp", downloadMimeType("sticker.webp"))
        assertEquals("application/octet-stream", downloadMimeType("archive.bin"))
    }

    private fun file(
        name: String = "photo.jpg",
        type: Int = 1,
        path: String = "/b/src/1/$name"
    ) = FileModel(
        name = name,
        fullname = name,
        displayname = name,
        path = path,
        thumbnail = path,
        type = type,
        propertySize = 1,
        width = 1,
        height = 1,
        tnWidth = 1,
        tnHeight = 1
    )

    private class FailingSaver : MediaDownloadSaver {
        var aborted = false
        var committed = false

        override suspend fun open(request: MediaDownloadRequest): MediaDownloadSession =
            object : MediaDownloadSession {
                override suspend fun write(buffer: ByteArray, length: Int) {
                    throw IOException("На диске нет места")
                }

                override suspend fun commit(): MediaDownloadLocation {
                    committed = true
                    return MediaDownloadLocation(request.fileName)
                }

                override suspend fun abort() {
                    aborted = true
                }
            }
    }
}
