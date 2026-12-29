package com.github.tor1ant.govnach.archive

import java.io.File

/**
 * Хранилище архивов тредов и распакованных медиа.
 *
 * Папка архивов — одна и та же для сохранения и просмотра: кнопка «сохранить тред»
 * кладёт туда zip, а экран «сохранённые треды» читает архивы именно из неё.
 * [cacheDirectory] — временное место для медиа открытого архива: его можно чистить,
 * не трогая сами архивы.
 */
interface ThreadArchiveStore {
    fun archiveDirectory(): File
    fun cacheDirectory(): File
}

/** Платформенная папка архивов: desktop — Документы/Govnach/Threads, Android — папка приложения. */
expect fun platformThreadArchiveStore(): ThreadArchiveStore
