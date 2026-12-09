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
    val postedAt: Long = 0L,
    /** Мои посты в треде: ответы на них подсвечиваются и считаются ответами мне. */
    val postNums: List<Int> = emptyList(),
    /**
     * Посты, которые уже были в треде в момент, когда я написал. Всё из этого набора
     * считается прочитанным: иначе первый же опрос объявил бы «новыми» все ответы,
     * пришедшие до моего поста.
     */
    val seenNums: List<Int> = emptyList(),
    /**
     * Ответы, которые ещё не открыты в треде. Живут здесь, а не в экране, чтобы панель
     * трекера видела непрочитанное, пока экран треда вообще не открыт.
     */
    val unreadNums: List<Int> = emptyList()
) {
    val unreadCount: Int get() = unreadNums.size
}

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

    /**
     * Зафиксировать конкретный пост в треде. Добавляет номер поста к списку
     * трекеров постов в этом треде. Обновляет существующий тред или создаёт новый.
     *
     * [existingNums] — номера постов, уже загруженных из треда в момент отправки: они
     * попадают в [TrackedThread.seenNums], чтобы опрос не счёл их новыми ответами.
     */
    fun recordPost(
        board: Board,
        threadNum: Int,
        postNum: Int,
        subject: String = "",
        existingNums: Collection<Int> = emptyList(),
        /**
         * Номер моего поста, на который отвечает этот пост (0 — не ответ мне).
         * Если ответил сам себе, пост не считается прочитанным: иначе собственный
         * ответ молча теряется, и уведомления о нём не будет никогда.
         */
        replyToMyPost: Int = 0
    ) {
        val now = System.currentTimeMillis()
        val baseline = existingNums.filter { it != postNum }.toList()
        val next = synchronized(lock) {
            val existing = _threads.value.firstOrNull { it.board.id == board.id && it.threadNum == threadNum }

            if (existing != null) {
                // Обновляем существующий тред: добавляем номер поста к его списку.
                val updated = existing.copy(
                    postedAt = now,
                    subject = subject,
                    postNums = (existing.postNums + postNum).distinct(),
                    seenNums = (existing.seenNums + baseline + postNum).distinct(),
                    // Ответ самому себе — непрочитанное: покажем бейдж и уведомим.
                    unreadNums = if (replyToMyPost != 0 && replyToMyPost in existing.postNums) {
                        (existing.unreadNums + postNum).distinct()
                    } else {
                        existing.unreadNums
                    }
                )
                _threads.value.map { thread ->
                    if (thread.board.id == board.id && thread.threadNum == threadNum) updated else thread
                }
            } else {
                // Создаём новый тред с этим постом
                val current = _threads.value
                listOf(TrackedThread(
                    board = board,
                    threadNum = threadNum,
                    subject = subject,
                    postedAt = now,
                    postNums = listOf(postNum),
                    seenNums = (baseline + postNum).distinct()
                )) + current
            }
        }
        _threads.value = next
        storeRef.save(next)
    }

    /**
     * Отметить посты треда как прочитанные. Зовётся, когда ответ уже показан пользователю,
     * чтобы следующий опрос не уведомлял о нём повторно.
     */
    fun markSeen(boardId: String, threadNum: Int, nums: Collection<Int>) {
        if (nums.isEmpty()) return
        val next = synchronized(lock) {
            _threads.value.map { thread ->
                if (thread.board.id == boardId && thread.threadNum == threadNum) {
                    thread.copy(
                        seenNums = (thread.seenNums + nums).distinct(),
                        // Прочитанный ответ перестаёт быть непрочитанным.
                        unreadNums = thread.unreadNums - nums.toSet()
                    )
                } else {
                    thread
                }
            }
        }
        _threads.value = next
        storeRef.save(next)
    }

    /**
     * Записать новые ответы как непрочитанные. Зовёт фоновый опрос: он видит чужие
     * ответы раньше, чем пользователь откроет тред. Уже прочитанные ([TrackedThread.seenNums])
     * сюда не попадут — их отфильтровал вызывающий.
     */
    fun addUnread(boardId: String, threadNum: Int, nums: Collection<Int>) {
        if (nums.isEmpty()) return
        val next = synchronized(lock) {
            _threads.value.map { thread ->
                if (thread.board.id == boardId && thread.threadNum == threadNum) {
                    thread.copy(unreadNums = (thread.unreadNums + nums).distinct())
                } else {
                    thread
                }
            }
        }
        _threads.value = next
        storeRef.save(next)
    }

    /** Всё непрочитанное прочитано: пользователь открыл тред. */
    fun markAllRead(boardId: String, threadNum: Int) {
        val next = synchronized(lock) {
            _threads.value.map { thread ->
                if (thread.board.id == boardId && thread.threadNum == threadNum && thread.unreadNums.isNotEmpty()) {
                    thread.copy(
                        unreadNums = emptyList(),
                        // Непрочитанное становится прочитанным, иначе опрос вернёт его снова.
                        seenNums = (thread.seenNums + thread.unreadNums).distinct()
                    )
                } else {
                    thread
                }
            }
        }
        _threads.value = next
        storeRef.save(next)
    }

    /** Сколько всего непрочитанных ответов по всем тредам — для бейджа на панели. */
    fun totalUnread(threads: List<TrackedThread> = _threads.value): Int = threads.sumOf { it.unreadCount }

    /** Убрать тред из трекера. */
    fun remove(boardId: String, threadNum: Int) {
        val next = synchronized(lock) {
            _threads.value.filterNot { it.board.id == boardId && it.threadNum == threadNum }
        }
        _threads.value = next
        storeRef.save(next)
    }
}
