package com.github.tor1ant.govnach.ui.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.openapitools.client.models.FileModel

private sealed interface DownloadUiState {
    data object Idle : DownloadUiState
    data object Downloading : DownloadUiState
    data class Saved(val location: MediaDownloadLocation) : DownloadUiState
    data class Failed(val message: String) : DownloadUiState
}

/**
 * Маленькая кнопка-значок скачивания поверх просмотрщика, без текстовой подписи.
 * Скачивается исходный файл поста (не превью), на Android — в «Загрузки» через MediaStore,
 * на desktop — в папку Downloads. Пока идёт загрузка, на месте значка крутится индикатор;
 * при закрытии окна загрузка отменяется, а недокачанный временный файл удаляется.
 */
@Composable
fun MediaDownloadButton(
    file: FileModel,
    modifier: Modifier = Modifier
) {
    val downloader: MediaDownloader = koinInject()
    val scope = rememberCoroutineScope()
    var state by remember(file) { mutableStateOf<DownloadUiState>(DownloadUiState.Idle) }
    var job by remember { mutableStateOf<Job?>(null) }

    // Переключили файл в том же окне/панели или ушли с экрана — старую загрузку
    // отменяем, чтобы её прогресс не попал на новое медиа и временный файл убрался.
    DisposableEffect(file) {
        onDispose {
            job?.cancel()
            job = null
        }
    }

    LaunchedEffect(state) {
        if (state is DownloadUiState.Saved) {
            delay(SAVED_MESSAGE_VISIBLE_MS)
            if (state is DownloadUiState.Saved) state = DownloadUiState.Idle
        }
    }

    val requestPermission = rememberMediaDownloadPermission(
        onDenied = {
            state = DownloadUiState.Failed(
                "Нужно разрешение на доступ к памяти, чтобы сохранить файл в «Загрузки»"
            )
        }
    )

    fun startDownload() {
        if (state is DownloadUiState.Downloading) return
        job?.cancel()
        state = DownloadUiState.Downloading
        job = scope.launch {
            val result = downloader.download(file)
            state = when (result) {
                is MediaDownloadResult.Saved -> DownloadUiState.Saved(result.location)
                is MediaDownloadResult.Failed -> DownloadUiState.Failed(result.message)
            }
        }
    }

    val onClick = { requestPermission { startDownload() } }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        when (val current = state) {
            DownloadUiState.Idle -> DownloadIconButton(label = "Скачать", onClick = onClick)

            DownloadUiState.Downloading -> DownloadSpinner()

            is DownloadUiState.Saved -> {
                DownloadIconButton(label = "Скачать", onClick = onClick)
                DownloadMessage(
                    text = "Сохранено в «${current.location.folderLabel}»: ${current.location.fileName}",
                    error = false
                )
            }

            is DownloadUiState.Failed -> {
                DownloadIconButton(label = "Повторить", onClick = onClick)
                DownloadMessage(text = current.message, error = true)
            }
        }
    }
}

@Composable
private fun DownloadIconButton(label: String, onClick: () -> Unit) {
    val container = MaterialTheme.colorScheme.secondaryContainer
    val content = MaterialTheme.colorScheme.onSecondaryContainer
    Box(
        modifier = Modifier
            .size(36.dp)
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(container)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label }
            .padding(9.dp),
        contentAlignment = Alignment.Center
    ) {
        DownloadGlyph(modifier = Modifier.fillMaxSize(), color = content)
    }
}

@Composable
private fun DownloadSpinner() {
    Box(
        modifier = Modifier
            .size(36.dp)
            .shadow(4.dp, CircleShape)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .semantics { contentDescription = "Скачивание" },
        contentAlignment = Alignment.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun DownloadMessage(text: String, error: Boolean) {
    Surface(
        modifier = Modifier.widthIn(max = 300.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
        shadowElevation = 4.dp
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
private fun DownloadGlyph(modifier: Modifier = Modifier, color: Color) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.11f
        val shaftBottom = Offset(size.width * 0.5f, size.height * 0.68f)
        drawLine(
            color = color,
            start = Offset(size.width * 0.5f, size.height * 0.12f),
            end = shaftBottom,
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = shaftBottom,
            end = Offset(size.width * 0.25f, size.height * 0.45f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = shaftBottom,
            end = Offset(size.width * 0.75f, size.height * 0.45f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(size.width * 0.16f, size.height * 0.88f),
            end = Offset(size.width * 0.84f, size.height * 0.88f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

private const val SAVED_MESSAGE_VISIBLE_MS = 5_000L
