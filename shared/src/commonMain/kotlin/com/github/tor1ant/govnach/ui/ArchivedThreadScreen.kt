package com.github.tor1ant.govnach.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.archive.ArchivedThread
import com.github.tor1ant.govnach.archive.ThreadArchiveLoadResult
import com.github.tor1ant.govnach.archive.ThreadArchiver
import com.github.tor1ant.govnach.ui.media.MediaPaths
import com.github.tor1ant.govnach.ui.media.MediaViewer
import com.github.tor1ant.govnach.ui.media.MediaViewerRequest
import com.github.tor1ant.govnach.ui.media.PlatformMediaOpener
import com.github.tor1ant.govnach.ui.media.mediaPlatformContext
import org.koin.compose.koinInject
import org.openapitools.client.models.FileModel

private sealed interface ArchivedThreadState {
    data object Loading : ArchivedThreadState
    data class Loaded(val thread: ArchivedThread) : ArchivedThreadState
    data class Error(val message: String) : ArchivedThreadState
}

/**
 * Сохранённый тред целиком: те же карточки постов, что и в живом треде, но
 * источник — распакованный архив, а не сеть. Ответить или обновить такой тред
 * нельзя: это снимок на момент сохранения.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ArchivedThreadScreen(
    archivePath: String,
    onBack: () -> Unit
) {
    val archiver: ThreadArchiver = koinInject()
    val mediaOpener: PlatformMediaOpener = koinInject()
    val mediaContext = mediaPlatformContext
    var state by remember(archivePath) { mutableStateOf<ArchivedThreadState>(ArchivedThreadState.Loading) }
    var reloadToken by remember(archivePath) { mutableStateOf(0) }

    LaunchedEffect(archivePath, reloadToken) {
        state = ArchivedThreadState.Loading
        state = when (val result = archiver.loadArchive(archivePath)) {
            is ThreadArchiveLoadResult.Loaded -> ArchivedThreadState.Loaded(result.thread)
            is ThreadArchiveLoadResult.Failed -> ArchivedThreadState.Error(result.message)
        }
    }

    val listState = rememberLazyListState()
    var viewingFile by remember(archivePath) { mutableStateOf<FileModel?>(null) }
    var playingFile by remember(archivePath) { mutableStateOf<FileModel?>(null) }
    val mediaOverlayOpen = viewingFile != null || playingFile != null

    // На Android системный «назад» сначала закрывает просмотр медиа, а не выходит из треда.
    BackHandler(enabled = mediaOverlayOpen) {
        viewingFile = null
        playingFile = null
    }

    val loaded = state as? ArchivedThreadState.Loaded
    val thread = loaded?.thread
    val unavailableByPost = remember(thread) {
        thread?.unavailableMedia.orEmpty()
            .mapNotNull { key ->
                val postNum = key.substringBefore(':').toIntOrNull() ?: return@mapNotNull null
                val index = key.substringAfter(':').toIntOrNull() ?: return@mapNotNull null
                postNum to index
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { it.value.toSet() }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text(
                            text = thread?.manifest?.let { "/${it.boardId}/${it.threadNum}" } ?: "Сохранённый тред",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = thread?.manifest?.let { manifest ->
                                manifest.threadSubject.ifBlank { manifest.boardName }.ifBlank { "архив треда" }
                            } ?: "архив треда",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = { BackButton(onClick = onBack) },
                actions = {
                    val htmlFile = thread?.htmlFile
                    if (htmlFile != null) {
                        TextButton(onClick = {
                            mediaOpener.open(mediaContext, htmlFile.toURI().toString())
                        }) {
                            Text("🌐 в браузере", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (val current = state) {
                ArchivedThreadState.Loading -> {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                }

                is ArchivedThreadState.Error -> {
                    ErrorState(
                        message = current.message,
                        onRetry = { reloadToken++ }
                    )
                }

                is ArchivedThreadState.Loaded -> {
                    val archived = current.thread
                    Column(modifier = Modifier.fillMaxSize()) {
                        ArchivedThreadBanner(archived)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(archived.posts, key = { it.num }) { post ->
                                    PostCard(
                                        post = post,
                                        onImageClick = { viewingFile = it },
                                        onVideoClick = { playingFile = it },
                                        onExternalClick = { file ->
                                            mediaOpener.openFile(
                                                context = mediaContext,
                                                file = file,
                                                url = MediaPaths.src(file),
                                                pageUrl = ""
                                            )
                                        },
                                        unavailableFiles = unavailableByPost[post.num].orEmpty()
                                    )
                                }
                            }

                            if (listState.canScrollBackward || listState.canScrollForward) {
                                ThreadScrollButtons(
                                    listState = listState,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = 12.dp, bottom = 12.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Просмотр медиа поверх ленты. Источник — уже распакованные файлы архива.
            val openMedia = viewingFile ?: playingFile
            MediaViewer(
                request = openMedia?.let { MediaViewerRequest(it) },
                onDismiss = {
                    viewingFile = null
                    playingFile = null
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Плашка снимка: сколько постов, когда сохранён и сколько файлов не доехало в архив. */
@Composable
private fun ArchivedThreadBanner(thread: ArchivedThread) {
    val missing = thread.unavailableMedia.size
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(
                text = buildString {
                    append("📦 сохранённый тред · постов: ")
                    append(thread.postCount)
                    append(" · ")
                    append(formatArchiveTime(thread.manifest.savedAtMillis))
                },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (missing > 0) {
                Text(
                    text = "файлов не сохранено в архиве: $missing",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
