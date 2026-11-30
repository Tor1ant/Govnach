package com.github.tor1ant.govnach.ui.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.openapitools.client.models.Board
import java.util.concurrent.Executors
import java.util.prefs.Preferences

/**
 * Тред, в который пользователь оставил ответ: доска, номер треда и тема.
 * История хранится между запусками — панель трекера справа внизу слетает с экрана,
 * но не забывает, где человек уже писал.
 */
@Serializable
data class TrackedThread(
    val board: Board,
    val threadNum: Int,
    val subject: String = "",
    val postedAt: Long = 0L
)

interface ReplyTrackerStore {
    fun load(): List<TrackedThread>

    fun save(threads: List<TrackedThread>) = Unit
}

/**
 * Хранилище трекера в java.util.prefs: список JSON в одном ключе. Запись редкая,
 * но всё равно уходит в отдельный поток — диск в кадре не нужен.
 */
object PreferencesReplyTrackerStore : ReplyTrackerStore {

    private const val KEY = "ui.trackedThreads"

    private val prefs: Preferences? = try {
        Preferences.userRoot().node("com/github/tor1ant/govnach")
    } catch (e: Exception) {
        null
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "govnach-tracker-save").apply { isDaemon = true }
    }

    override fun load(): List<TrackedThread> = try {
        prefs?.get(KEY, null)
            ?.let { json.decodeFromString(ListSerializer(TrackedThread.serializer()), it) }
            .orEmpty()
    } catch (e: Exception) {
        emptyList()
    }

    override fun save(threads: List<TrackedThread>) {
        val node = prefs ?: return
        try {
            writer.execute {
                try {
                    node.put(KEY, json.encodeToString(ListSerializer(TrackedThread.serializer()), threads))
                    node.flush()
                } catch (e: Exception) {
                    // Не сумели сохранить — трекер всё равно живёт в рамках сессии.
                }
            }
        } catch (e: Exception) {
            // Исполнитель уже остановлен.
        }
    }
}

/**
 * Список тредов, в которых пользователь оставил ответ — по последней активности сверху.
 * Один экземпляр на приложение (Koin).
 */
class ReplyTracker(
    store: ReplyTrackerStore = PreferencesReplyTrackerStore
) {
    private val _threads = MutableStateFlow(store.load())
    val threads: StateFlow<List<TrackedThread>> = _threads.asStateFlow()

    private val lock = Any()
    private val storeRef = store

    /**
     * Зафиксировать ответ в треде. Повторные ответы в тот же тред обновляют время,
     * а не плодят дубль.
     */
    fun record(board: Board, threadNum: Int, subject: String = "") {
        val now = System.currentTimeMillis()
        val next = synchronized(lock) {
            val current = _threads.value.filter { !(it.board.id == board.id && it.threadNum == threadNum) }
            listOf(TrackedThread(board = board, threadNum = threadNum, subject = subject, postedAt = now)) + current
        }
        _threads.value = next
        storeRef.save(next)
    }

    /** Убрать тред из трекера. */
    fun remove(boardId: String, threadNum: Int) {
        val next = synchronized(lock) {
            _threads.value.filterNot { it.board.id == boardId && it.threadNum == threadNum }
        }
        _threads.value = next
        storeRef.save(next)
    }
}
