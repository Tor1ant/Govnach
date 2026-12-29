package com.github.tor1ant.govnach.ui.media

import android.Manifest
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.github.tor1ant.govnach.ui.notify.androidAppContextOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

actual fun platformMediaDownloadSaver(): MediaDownloadSaver =
    androidAppContextOrNull()?.let(::AndroidMediaDownloadSaver) ?: UnavailableMediaDownloadSaver

@Composable
actual fun rememberMediaDownloadPermission(onDenied: () -> Unit): (onGranted: () -> Unit) -> Unit {
    val context = LocalContext.current
    val currentOnDenied by rememberUpdatedState(onDenied)
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pending
        pending = null
        if (granted) action?.invoke() else currentOnDenied()
    }

    return remember(context, launcher) {
        { onGranted ->
            val needsLegacyPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) != PackageManager.PERMISSION_GRANTED

            if (!needsLegacyPermission) {
                onGranted()
            } else {
                pending = onGranted
                launcher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
}

/**
 * Android 10+ пишет в общую «Загрузки» через MediaStore: разрешение не нужно, а файл
 * появляется в проводнике и галерее как обычно. На Android 7–9 используется публичная
 * папка Download; разрешение на неё спрашивает [rememberMediaDownloadPermission].
 */
class AndroidMediaDownloadSaver(context: Context) : MediaDownloadSaver {
    private val appContext = context.applicationContext

    override suspend fun open(request: MediaDownloadRequest): MediaDownloadSession =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                openMediaStore(request)
            } else {
                openLegacy(request)
            }
        }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun openMediaStore(request: MediaDownloadRequest): MediaDownloadSession {
        val resolver = appContext.contentResolver
        val existing = existingDownloadNames(resolver)
        val fileName = uniqueDownloadName(request.fileName) { it in existing }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, request.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, DOWNLOADS_RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Не удалось создать файл в «Загрузки»")
        val output = try {
            resolver.openOutputStream(uri, "w")
                ?: throw IOException("Не удалось открыть файл в «Загрузки» для записи")
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }

        return MediaStoreDownloadSession(resolver, uri, fileName, output)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private fun existingDownloadNames(resolver: ContentResolver): Set<String> = buildSet {
        runCatching {
            resolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(DOWNLOADS_RELATIVE_PATH),
                null
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(column)?.let { add(it) }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun openLegacy(request: MediaDownloadRequest): MediaDownloadSession {
        val directory = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Не удалось создать папку загрузок")
        }
        if (!directory.isDirectory) throw IOException("Папка загрузок недоступна")

        val temporary = try {
            File.createTempFile(".govnach-", ".part", directory)
        } catch (e: IOException) {
            throw IOException("Не удалось создать файл в «Загрузки»", e)
        }
        val output = try {
            FileOutputStream(temporary)
        } catch (e: IOException) {
            temporary.delete()
            throw IOException("Не удалось открыть файл в «Загрузки» для записи", e)
        }
        return LegacyDownloadSession(directory, request.fileName, temporary, output)
    }
}

@RequiresApi(Build.VERSION_CODES.Q)
private class MediaStoreDownloadSession(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private val fileName: String,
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
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            if (resolver.update(uri, values, null, null) <= 0) {
                throw IOException("Не удалось сохранить файл в «Загрузки»")
            }
            finished = true
            MediaDownloadLocation(fileName = fileName)
        } catch (e: Exception) {
            cleanup()
            throw e
        }
    }

    override suspend fun abort() {
        withContext(NonCancellable + Dispatchers.IO) { cleanup() }
    }

    private fun cleanup() {
        if (finished) return
        finished = true
        runCatching { output.close() }
        runCatching { resolver.delete(uri, null, null) }
    }
}

private class LegacyDownloadSession(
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
            val name = uniqueDownloadName(desiredName) { File(directory, it).exists() }
            val target = File(directory, name)
            if (!temporary.renameTo(target)) {
                throw IOException("Не удалось сохранить файл в «Загрузки»")
            }
            finished = true
            MediaDownloadLocation(fileName = name)
        } catch (e: Exception) {
            cleanup()
            throw e
        }
    }

    override suspend fun abort() {
        withContext(NonCancellable + Dispatchers.IO) { cleanup() }
    }

    private fun cleanup() {
        if (finished) return
        finished = true
        runCatching { output.close() }
        temporary.delete()
    }
}

private object UnavailableMediaDownloadSaver : MediaDownloadSaver {
    override suspend fun open(request: MediaDownloadRequest): MediaDownloadSession =
        throw IOException("Хранилище недоступно")
}

private val DOWNLOADS_RELATIVE_PATH = Environment.DIRECTORY_DOWNLOADS + File.separator
