package com.github.tor1ant.govnach.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.archive.ThreadArchiveSummary
import com.github.tor1ant.govnach.archive.ThreadArchiver
import com.github.tor1ant.govnach.archive.rememberArchiveFilePicker
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Сохранённые треды: архивы из папки архивов тредов. Клик по архиву открывает
 * тред целиком без сети. Архив можно выбрать и в системном проводнике — тогда
 * он сначала копируется во временную папку приложения.
 */
@Composable
fun SavedThreadsScreen(
    onOpenArchive: (String) -> Unit,
    onBack: () -> Unit
) {
    val archiver: ThreadArchiver = koinInject()
    var archives by remember { mutableStateOf<List<ThreadArchiveSummary>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reloadToken by remember { mutableStateOf(0) }
    val folder = remember { archiver.archiveDirectory() }

    LaunchedEffect(reloadToken) {
        loading = true
        error = null
        try {
            archives = archiver.listArchives()
        } catch (e: Exception) {
            error = e.message ?: "Не удалось прочитать папку архивов"
        } finally {
            loading = false
        }
    }

    val pickArchive = rememberArchiveFilePicker { path -> onOpenArchive(path) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text("Сохранённые треды", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "архивы из папки Govnach/Threads",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = { BackButton(onClick = onBack) },
                actions = {
                    TextButton(onClick = { reloadToken++ }, enabled = !loading) {
                        Text("обновить", style = MaterialTheme.typography.labelLarge)
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Где лежат архивы: путь нужен, чтобы найти их в проводнике.
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(
                        text = "Папка архивов тредов",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = folder.absolutePath,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(onClick = pickArchive) {
                        Text("📂 выбрать файл архива…")
                    }
                }
            }

            Box(modifier = Modifier.fillMaxSize()) {
                when {
                    loading && archives == null -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }

                    error != null -> {
                        ErrorState(
                            message = error ?: "Не удалось прочитать папку архивов",
                            onRetry = { reloadToken++ }
                        )
                    }

                    archives.orEmpty().isEmpty() -> {
                        EmptySavedThreads()
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(archives.orEmpty(), key = { it.filePath }) { archive ->
                                SavedThreadCard(
                                    archive = archive,
                                    onClick = { onOpenArchive(archive.filePath) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptySavedThreads() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "📦",
            style = MaterialTheme.typography.headlineMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "В папке архивов тредов пока нет сохранённых тредов",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "Откройте тред и нажмите «сохранить тред» в его шапке.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SavedThreadCard(archive: ThreadArchiveSummary, onClick: () -> Unit) {
    AppCard(onClick = onClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp)
        ) {
            Text(
                text = archive.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "/${archive.boardId}/${archive.threadNum}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "постов: ${archive.postCount}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = buildString {
                    append(formatArchiveTime(archive.savedAtMillis))
                    append(" · ")
                    append(formatArchiveSize(archive.sizeBytes))
                    if (archive.boardName.isNotBlank()) {
                        append(" · ")
                        append(archive.boardName)
                    }
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = archive.fileName,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun formatArchiveTime(millis: Long): String {
    if (millis <= 0L) return "дата неизвестна"
    return runCatching {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(millis))
    }.getOrDefault("дата неизвестна")
}

internal fun formatArchiveSize(bytes: Long): String = when {
    bytes >= 1_048_576 -> String.format(Locale.getDefault(), "%.1f МБ", bytes / 1_048_576.0)
    bytes >= 1024 -> "${bytes / 1024} КБ"
    else -> "$bytes Б"
}
