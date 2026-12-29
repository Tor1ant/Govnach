package com.github.tor1ant.govnach.archive

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.github.tor1ant.govnach.ui.notify.androidAppContextOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android: папка архивов — внешняя папка приложения (Documents/Threads), доступная
 * без разрешений на память. Распакованные медиа — во внутреннем кэше приложения:
 * оттуда их отдаёт FileProvider, когда архивный файл открывают системным плеером.
 */
actual fun platformThreadArchiveStore(): ThreadArchiveStore = object : ThreadArchiveStore {
    override fun archiveDirectory(): File {
        val context = androidAppContextOrNull() ?: return File(
            System.getProperty("java.io.tmpdir") ?: ".",
            "govnach-threads"
        )
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS) ?: context.filesDir
        return File(base, "Threads")
    }

    override fun cacheDirectory(): File {
        val context = androidAppContextOrNull() ?: return File(
            System.getProperty("java.io.tmpdir") ?: ".",
            "govnach-archive-cache"
        )
        return File(context.cacheDir, "thread-archives")
    }
}

/**
 * Android: архив выбирают в системном пикере документов (SAF). Провайдер отдаёт
 * content://, поэтому выбранный файл сначала копируется во временную папку приложения.
 */
@Composable
actual fun rememberArchiveFilePicker(onPicked: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnPicked by rememberUpdatedState(onPicked)

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val path = copyPickedArchive(context, uri)
            if (path != null) currentOnPicked(path)
        }
    }

    return remember(launcher) {
        {
            // Часть провайдеров не знает MIME .zip и отдаёт octet-stream — просим оба.
            launcher.launch(
                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
            )
        }
    }
}

private suspend fun copyPickedArchive(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    runCatching {
        val dir = File(context.cacheDir, "picked-archives").apply { mkdirs() }
        val target = uniquePickedFile(dir, pickedArchiveName(context, uri))
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use(input::copyTo)
        } ?: return@runCatching null
        target.absolutePath
    }.getOrNull()
}

private fun pickedArchiveName(context: Context, uri: Uri): String {
    val fromProvider = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
    val raw = fromProvider?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment.orEmpty()
    val leaf = raw.substringAfterLast('/')
    return leaf.ifBlank { "thread.zip" }
}

private fun uniquePickedFile(dir: File, name: String): File {
    var candidate = File(dir, name)
    if (!candidate.exists()) return candidate
    val base = name.substringBeforeLast('.', name)
    val extension = name.substringAfterLast('.', "")
    val suffix = if (extension.isEmpty()) "" else ".$extension"
    var counter = 1
    while (candidate.exists()) {
        candidate = File(dir, "$base ($counter)$suffix")
        counter++
    }
    return candidate
}
