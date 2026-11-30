package com.github.tor1ant.govnach.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.ui.media.FileKind
import com.github.tor1ant.govnach.ui.media.FileThumb
import com.github.tor1ant.govnach.ui.media.MediaViewer
import com.github.tor1ant.govnach.ui.media.MediaViewerRequest
import com.github.tor1ant.govnach.ui.media.kind
import com.github.tor1ant.govnach.ui.model.TrackedThread
import org.koin.compose.koinInject
import org.openapitools.client.models.FileModel
import org.openapitools.client.models.ThreadPreview

/** Файл ОП-поста, который сейчас открыт в просмотрщике прямо из списка трекера. */
private data class TrackedFile(
    val file: FileModel,
    val boardId: String,
    val threadNum: Int
)

/**
 * Небольшое окно справа внизу со списком тредов, в которых пользователь оставил ответ.
 * По умолчанию — чип с числом; по клику разворачивается в список. Клик по строке
 * открывает тред, крестик в заголовке сворачивает панель, крестик на строке убирает
 * тред из трекера, клик по превью ОП-поста открывает медиа прямо из списка.
 */
@Composable
fun ReplyTrackerPanel(
    threads: List<TrackedThread>,
    onOpenThread: (TrackedThread) -> Unit,
    onRemove: (TrackedThread) -> Unit,
    modifier: Modifier = Modifier
) {
    if (threads.isEmpty()) return

    var expanded by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<TrackedFile?>(null) }

    val client: Client = koinInject()
    // Превью ОП-постов: трекер хранит только номера, превью берём из каталога доски.
    var previews by remember { mutableStateOf<Map<Pair<String, Int>, ThreadPreview>>(emptyMap()) }
    LaunchedEffect(threads) {
        val boards = threads.map { it.board.id }.distinct()
        val fetched = mutableMapOf<Pair<String, Int>, ThreadPreview>()
        for (boardId in boards) {
            runCatching { client.getThreads(boardId) }.getOrNull()?.let { list ->
                for (t in list) fetched[boardId to t.num] = t
            }
        }
        previews = fetched
    }

    Box(modifier = modifier) {
        Column(
            modifier = Modifier.align(Alignment.BottomEnd),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Box(
                    modifier = Modifier
                        .width(320.dp)
                        .shadow(6.dp, RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp))
                ) {
                    Column(modifier = Modifier.padding(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Ответы в тредах",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                            Text(
                                text = "✕",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .clickable { expanded = false }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 220.dp)
                        ) {
                            items(threads, key = { "${it.board.id}/${it.threadNum}" }) { item ->
                                val preview = previews[item.board.id to item.threadNum]
                                val thumbs = preview?.files.orEmpty().filter { file ->
                                    val kind = file.kind()
                                    kind == FileKind.Image || kind == FileKind.Video
                                }

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenThread(item) }
                                        .padding(horizontal = 4.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = "/${item.board.id}/${item.threadNum}",
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = item.subject.ifEmpty { item.board.name },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Text(
                                            text = "✕",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .clickable { onRemove(item) }
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                        )
                                    }

                                    if (thumbs.isNotEmpty()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            thumbs.take(3).forEach { file ->
                                                FileThumb(
                                                    file = file,
                                                    onClick = {
                                                        viewing = TrackedFile(file, item.board.id, item.threadNum)
                                                    },
                                                    maxThumbWidth = 90f,
                                                    maxThumbHeight = 60f
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .shadow(3.dp, RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(20.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "✔ ${threads.size}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
        }

        val current = viewing
        if (current != null) {
            MediaViewer(
                request = MediaViewerRequest(
                    current.file,
                    pageUrl = "https://2ch.hk/${current.boardId}/res/${current.threadNum}.html"
                ),
                onDismiss = { viewing = null },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
