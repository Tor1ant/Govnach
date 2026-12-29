package com.github.tor1ant.govnach.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

actual fun platformMediaDownloadSaver(): MediaDownloadSaver = DesktopMediaDownloadSaver()

@Composable
actual fun rememberMediaDownloadPermission(onDenied: () -> Unit): (onGranted: () -> Unit) -> Unit =
    remember { { onGranted -> onGranted() } }

/**
 * Desktop сохраняет файл в системную папку «Загрузки». Пишем во временный `.part`
 * в той же папке и только после успешного завершения атомарно заменяем им заранее
 * зарезервированное свободное имя: существующие файлы не перетираются, а оборванная
 * загрузка не оставляет в проводнике полуфайл.
 */
class DesktopMediaDownloadSaver(
    private val downloadsDirectory: () -> File = ::defaultDownloadsDirectory
) : MediaDownloadSaver {
    override suspend fun open(request: MediaDownloadRequest): MediaDownloadSession =
        withContext(Dispatchers.IO) {
            val directory = downloadsDirectory()
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("Не удалось создать папку загрузок: ${directory.path}")
            }
            if (!directory.isDirectory) {
                throw IOException("Папка загрузок недоступна: ${directory.path}")
            }

            val temporary = try {
                File.createTempFile("govnach-", ".part", directory)
            } catch (e: IOException) {
                throw IOException("Не удалось создать файл в папке загрузок", e)
            }
            val output = try {
                FileOutputStream(temporary)
            } catch (e: IOException) {
                temporary.delete()
                throw IOException("Не удалось открыть файл для записи", e)
            }
            DesktopDownloadSession(directory, request.fileName, temporary, output)
        }
}

internal fun defaultDownloadsDirectory(): File {
    val home = File(System.getProperty("user.home") ?: ".")
    val os = System.getProperty("os.name").orEmpty().lowercase()
    return when {
        os.contains("win") -> File(home, "Downloads")
        os.contains("mac") -> File(home, "Downloads")
        else -> xdgDownloadsDirectory(home) ?: File(home, "Downloads")
    }
}

/** В Linux «Загрузки» могут быть переименованы/локализованы — читаем XDG-настройку. */
private fun xdgDownloadsDirectory(home: File): File? {
    val configHome = System.getenv("XDG_CONFIG_HOME")
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?: File(home, ".config")
    val config = File(configHome, "user-dirs.dirs")
    if (!config.isFile) return null

    val line = runCatching {
        config.readLines().firstOrNull { it.trimStart().startsWith("XDG_DOWNLOAD_DIR=") }
    }.getOrNull() ?: return null

    var value = line.substringAfter("=").trim().removePrefix("\"").removeSuffix("\"")
    if (value.isEmpty()) return null
    value = value
        .replace("\$HOME", home.absolutePath)
        .replace("\${HOME}", home.absolutePath)
    return File(value).takeIf { it.isAbsolute }
}

private class DesktopDownloadSession(
    private val directory: File,
    private val desiredName: String,
    private val temporary: File,
    private val output: OutputStream
) : MediaDownloadSession {
    private var finished = false

    override suspend fun write(buffer: ByteArray, length: Int) {
        withContext(Dispatchers.IO) {
            check(!finished) { "Загрузка уже завершена" }
            output.write(buffer, 0, length)
        }
    }

    override suspend fun commit(): MediaDownloadLocation = withContext(Dispatchers.IO) {
        check(!finished) { "Загрузка уже завершена" }
        try {
            output.close()
            val target = reserveTarget()
            try {
                moveIntoPlace(target)
            } catch (e: Exception) {
                target.delete()
                throw e
            }
            finished = true
            MediaDownloadLocation(fileName = target.name)
        } catch (e: Exception) {
            cleanup()
            throw e
        }
    }

    private fun moveIntoPlace(target: File) {
        try {
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (e: AtomicMoveNotSupportedException) {
            // exFAT/сетевые диски не умеют атомарный rename: файл всё равно не перетирает
            // чужое имя, потому что место под него уже зарезервировано через createFile.
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override suspend fun abort() {
        withContext(NonCancellable + Dispatchers.IO) { cleanup() }
    }

    /**
     * Пустое имя резервируется атомарно через createFile: если между проверкой и
     * записью тот же файл создаст другое приложение, получим FileAlreadyExistsException
     * и возьмём следующее свободное имя вместо перезаписи.
     */
    private fun reserveTarget(): File {
        var index = 0
        while (true) {
            val target = File(directory, numberedDownloadName(desiredName, index))
            try {
                Files.createFile(target.toPath())
                return target
            } catch (e: FileAlreadyExistsException) {
                index++
            }
        }
    }

    private fun cleanup() {
        if (finished) return
        finished = true
        runCatching { output.close() }
        temporary.delete()
    }
}
