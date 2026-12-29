package com.github.tor1ant.govnach.archive

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.SwingUtilities

/**
 * Desktop: архивы тредов лежат в «Документах» пользователя, в папке Govnach/Threads.
 * Её видно в проводнике, и туда же смотрит диалог выбора архива.
 */
actual fun platformThreadArchiveStore(): ThreadArchiveStore = object : ThreadArchiveStore {
    override fun archiveDirectory(): File =
        File(File(System.getProperty("user.home") ?: ".", "Documents"), "Govnach/Threads")

    override fun cacheDirectory(): File =
        File(System.getProperty("java.io.tmpdir") ?: ".", "govnach-archive-cache")
}

/**
 * Desktop: выбор архива в родном диалоге ОС (AWT FileDialog). Диалог открывается
 * сразу в папке архивов тредов; фильтр пропускает только .zip.
 */
@Composable
actual fun rememberArchiveFilePicker(onPicked: (String) -> Unit): () -> Unit {
    val currentOnPicked by rememberUpdatedState(onPicked)
    val store = remember { platformThreadArchiveStore() }
    return remember(store) {
        {
            // Диалог модальный: ставим его в очередь EDT после текущего кадра.
            SwingUtilities.invokeLater {
                val path = openArchiveDialog(store.archiveDirectory())
                if (path != null) currentOnPicked(path)
            }
        }
    }
}

private fun openArchiveDialog(directory: File): String? = try {
    val dialog = FileDialog(null as Frame?, "Архив треда", FileDialog.LOAD)
    if (directory.isDirectory) dialog.directory = directory.absolutePath
    dialog.file = "*.zip"
    dialog.setFilenameFilter { _, name -> name.endsWith(".zip", ignoreCase = true) }
    dialog.isVisible = true
    val chosen = dialog.file ?: return null
    File(dialog.directory ?: directory.absolutePath, chosen).absolutePath
} catch (e: Exception) {
    // На headless-машине диалога нет — приложение не должно падать.
    null
}
