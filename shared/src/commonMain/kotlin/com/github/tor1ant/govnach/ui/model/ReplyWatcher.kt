package com.github.tor1ant.govnach.ui.model

import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.ui.notify.PlatformNotifier
import com.github.tor1ant.govnach.ui.notify.ReplyNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.openapitools.client.models.Post

/**
 * Фоновый наблюдатель за всеми отслеживаемыми тредами: пока приложение запущено,
 * раз в [intervalMs] перечитывает треды и копит непрочитанные ответы в [ReplyTracker].
 *
 * Зачем отдельно от экрана треда: экран живёт только пока его открыли, а уведомления
 * нужны «пока я в другом месте». Поэтому набор тредов берётся из трекера, а не из UI.
 *
 * Два правила, без которых фича вредна:
 * - ответ, пришедший до моего поста, не новый — его отсекает `seenNums` (baseline);
 * - свой собственный ответ не уведомление, но в подсветке он участвует.
 */
class ReplyWatcher(
    private val client: Client,
    private val tracker: ReplyTracker,
    private val notifier: PlatformNotifier,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    /**
     * Как получить посты треда. По умолчанию — сетевой клиент; тесты подменяют,
     * чтобы проверить логику без двача.
     */
    private val fetchPosts: suspend (boardId: String, threadNum: Int) -> List<Post> =
        { boardId, threadNum -> client.getThreadPosts(boardId, threadNum) }
) {
    /** Сейчас идёт опрос — панель показывает «обновляю». */
    private val _isPolling = MutableStateFlow(false)
    val isPolling: StateFlow<Boolean> = _isPolling.asStateFlow()

    /**
     * Итог последнего законченного прохода. Нужен, чтобы пользователь мог отличить
     * «ответов пока нет» от «опрос не работает»: без этого молчание панели
     * неотличимо от поломки, и приходится гадать, дошли ли уведомления вообще.
     */
    private val _lastPoll = MutableStateFlow<PollResult?>(null)
    val lastPoll: StateFlow<PollResult?> = _lastPoll.asStateFlow()

    /**
     * Опрос одного прохода по всем тредам. Возвращает то, что удалось найти: список
     * тредов с новыми ответами. Вынесено из [run] в отдельный suspend-метод,
     * чтобы это можно было проверить тестом без ожидания интервала.
     */
    suspend fun pollOnce(): List<TrackedThread> {
        val threads = tracker.threads.value.filter { it.postNums.isNotEmpty() }
        if (threads.isEmpty()) {
            // Тредов с моими постами нет — опрашивать нечего, но это не ошибка.
            _lastPoll.value = PollResult(checked = 0, failed = 0, newReplies = 0)
            return emptyList()
        }

        val updated = mutableListOf<TrackedThread>()
        var failed = 0
        var notified = 0

        for (thread in threads) {
            val posts = try {
                fetchPosts(thread.board.id, thread.threadNum)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Тред удалён, закрыт, доска недоступна — пропускаем его до следующего прохода.
                failed++
                client.log().failure(
                    "Опрос /${thread.board.id}/${thread.threadNum}",
                    "тред не перечитался, пропускаем",
                    e
                )
                continue
            }

            val fresh = freshReplies(thread, posts)
            if (fresh.isEmpty()) continue

            tracker.addUnread(
                boardId = thread.board.id,
                threadNum = thread.threadNum,
                nums = fresh.map { it.replyNum }
            )

            // Уведомляем и о своих ответах: «ответил себе и ушёл» — тоже ответ на мой пост,
            // и молча его потерять хуже, чем показать лишнее уведомление. Пока тред открыт,
            // свои ответы помечаются прочитанными и сюда не попадают.
            val toNotify = notificationReplies(fresh)
            if (toNotify.isNotEmpty()) {
                notified += toNotify.size
                notifier.show(
                    ReplyNotification(
                        board = thread.board,
                        threadNum = thread.threadNum,
                        subject = thread.subject,
                        count = toNotify.size,
                        lastReplyNum = toNotify.maxOf { it.replyNum },
                        // Свой ответ помечаем в тексте, чтобы уведомление не выглядело чужим.
                        mine = toNotify.all { it.fromMe }
                    )
                )
            }

            // Обновлённую версию читаем из трекера: addUnread уже записал unreadNums.
            tracker.threads.value
                .firstOrNull { it.board.id == thread.board.id && it.threadNum == thread.threadNum }
                ?.let(updated::add)
        }

        _lastPoll.value = PollResult(
            checked = threads.size - failed,
            failed = failed,
            newReplies = notified
        )
        return updated
    }

    /**
     * Новые ответы на мои посты в [thread] по свежему списку [posts].
     * «Новые» = не в `seenNums` и не уже лежащие в непрочитанном.
     */
    fun freshReplies(thread: TrackedThread, posts: List<Post>): List<ReplyHit> {
        val mine = thread.postNums.toSet()
        if (mine.isEmpty()) return emptyList()

        val alreadyKnown = thread.seenNums.toSet() + thread.unreadNums.toSet()
        return unseenReplies(detectReplies(posts, mine = mine, myPosts = mine), alreadyKnown)
    }

    /**
     * Бесконечный цикл опроса. Останавливается отменой корутины (закрытие приложения).
     * Первый проход — сразу: пользователь мог вернуться к приложению после долгой паузы.
     */
    suspend fun run() {
        while (true) {
            _isPolling.value = true
            try {
                pollOnce()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                client.log().failure("Опрос тредов", "проход не удался", e)
                // Проход упал целиком — панель должна это показать, а не молчать.
                _lastPoll.value = PollResult(checked = 0, failed = 1, newReplies = 0)
            } finally {
                _isPolling.value = false
            }
            delay(intervalMs)
        }
    }

    companion object {
        /** Как часто перечитывать отслеживаемые треды, пока приложение запущено. */
        const val DEFAULT_INTERVAL_MS = 60_000L
    }
}

/**
 * Что дал один проход опроса. Панель трекера показывает это как «проверено N тредов»,
 * чтобы молчание было отличимо от бездействия.
 */
data class PollResult(
    /** Сколько тредов реально удалось перечитать. */
    val checked: Int,
    /** Сколько тредов не удалось перечитать (сеть, тред удалён). */
    val failed: Int,
    /** Сколько новых чужих ответов нашли — по ним и ушли уведомления. */
    val newReplies: Int,
    /** Время окончания прохода, мс от эпохи. */
    val at: Long = System.currentTimeMillis()
) {
    /** Все треды отвалились — вероятнее всего, нет сети. */
    val allFailed: Boolean get() = checked == 0 && failed > 0
}
