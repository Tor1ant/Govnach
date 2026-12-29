package com.github.tor1ant.govnach.ui.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.net.URI

/**
 * Android-реализация открытия медиа вне приложения: у платформы нет окон ОС, поэтому
 * и аудио, и картинки отдаются системному обработчику intent'ов.
 */
class AndroidMediaOpener : PlatformMediaOpener {
    override fun open(context: PlatformUiContext, url: String): Boolean = try {
        val ctx = context.value as Context
        if (url.startsWith("file:")) {
            startLocalFileIntent(ctx, File(URI(url)))
        } else {
            startViewIntent(ctx, url)
        }
        true
    } catch (e: Exception) {
        false
    }
}

actual fun platformMediaOpener(): PlatformMediaOpener = AndroidMediaOpener()

actual val mediaPlatformContext: PlatformUiContext
    @Composable
    get() = PlatformUiContext(LocalContext.current)

/** У Android нет отдельных окон ОС для просмотрщика — используется внутриэкранная панель. */
@Composable
actual fun MediaViewerHost(request: MediaViewerRequest?, onClosed: () -> Unit): Boolean = false

private fun startViewIntent(context: Context, url: String) {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
}

/**
 * Локальный файл архива нельзя отдавать как file:// — Android 7+ роняет приложение
 * с FileUriExposedException. Отдаём content:// через FileProvider и выдаём
 * получателю право чтения.
 */
private fun startLocalFileIntent(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, downloadMimeType(file.name))
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}
