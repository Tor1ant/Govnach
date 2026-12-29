package com.github.tor1ant.govnach.ui.media

import androidx.compose.runtime.Composable

/** Платформенный приёмник файлов: Desktop пишет в Downloads, Android — через MediaStore. */
expect fun platformMediaDownloadSaver(): MediaDownloadSaver

/**
 * На Android до 10-й версии запись в общую папку «Загрузки» требует разрешения
 * WRITE_EXTERNAL_STORAGE. Хук показывает системный запрос и вызывает [onGranted]
 * только после согласия; при отказе зовёт [onDenied]. На desktop разрешение не нужно.
 */
@Composable
expect fun rememberMediaDownloadPermission(onDenied: () -> Unit): (onGranted: () -> Unit) -> Unit
