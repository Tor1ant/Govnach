package com.github.tor1ant.govnach.archive

import androidx.compose.runtime.Composable

/**
 * Выбор архива треда через системный проводник. [onPicked] получает локальный путь
 * к архиву: на desktop это путь из диалога ОС, на Android выбранное копируется
 * во временную папку приложения (SAF отдаёт content://).
 */
@Composable
expect fun rememberArchiveFilePicker(onPicked: (String) -> Unit): () -> Unit
