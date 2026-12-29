package com.github.tor1ant.govnach.ui.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.tor1ant.govnach.archive.ThreadArchiveManifest
import com.github.tor1ant.govnach.archive.ThreadArchiveSaveResult
import com.github.tor1ant.govnach.archive.ThreadArchiver
import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.client.EmojiCaptcha
import com.github.tor1ant.govnach.client.PostingDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.openapitools.client.models.Post

data class ThreadUiState(
    val posts: List<Post> = emptyList(),
    val isLoading: Boolean = true,
    val error: String? = null,
    val isPosting: Boolean = false,
    val postError: String? = null,
    val postedNum: Int? = null,
    /** Открытая emoji капча: пост уйдёт только после её решения. */
    val captcha: EmojiCaptcha? = null,
    val isCaptchaBusy: Boolean = false,
    val captchaError: String? = null,
    /** Сколько emoji уже выбрано в текущей капче. */
    val captchaPicks: Int = 0,
    /** Состояние сохранения треда в архив: кнопка «сохранить тред». */
    val archiveState: ThreadArchiveState = ThreadArchiveState.Idle
)

/** Что происходит с архивом треда. */
sealed interface ThreadArchiveState {
    data object Idle : ThreadArchiveState

    data class Saving(val downloadedFiles: Int = 0, val totalFiles: Int = 0) : ThreadArchiveState

    data class Saved(val result: ThreadArchiveSaveResult.Saved) : ThreadArchiveState

    data class Failed(val message: String) : ThreadArchiveState
}

/**
 * Постовый список одного треда. Создаётся на весь экран треда.
 */
class ThreadViewModel(
    private val client: Client,
    private val archiver: ThreadArchiver,
    private val boardId: String,
    private val threadNum: Int
) : ViewModel() {

    private val _uiState = MutableStateFlow(ThreadUiState())
    val uiState: StateFlow<ThreadUiState> = _uiState.asStateFlow()

    /** Черновик, который ждёт решения капчи. */
    private var pendingDraft: PostingDraft? = null

    // Загрузку запускает экран: на взрослой доске без подтверждения возраста тред
    // не запрашивается вовсе (см. ThreadScreen).

    /** [silent] — перезагрузка без спиннера: список остаётся на экране. */
    fun loadPosts(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) {
                _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            }

            try {
                val posts = client.getThreadPosts(boardId, threadNum)
                _uiState.value = _uiState.value.copy(
                    posts = posts,
                    isLoading = false,
                    error = if (posts.isEmpty()) "Тред пуст или был удалён" else null
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    error = "Ошибка загрузки треда: ${e.message}",
                    isLoading = false
                )
                client.log().failure("Тред /$boardId/$threadNum", "не удалось загрузить посты", e)
            }
        }
    }

    /** Отправка ответа в этот же тред. Композер проверяет черновик до вызова. */
    fun sendDraft(draft: PostingDraft) {
        pendingDraft = draft.copy(threadNum = threadNum)
        _uiState.value = _uiState.value.copy(captcha = null, captchaError = null)

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isCaptchaBusy = true, postError = null, postedNum = null)

            try {
                val captcha = client.requestEmojiCaptcha(boardId, threadNum)
                _uiState.value = _uiState.value.copy(isCaptchaBusy = false, captcha = captcha)
            } catch (e: Exception) {
                pendingDraft = null
                _uiState.value = _uiState.value.copy(
                    isCaptchaBusy = false,
                    postError = e.message ?: "Не удалось получить капчу"
                )
            }
        }
    }

    /** Клик по варианту emoji: на сервер уходит номер, обратно — новая клавиатура или решение. */
    fun clickCaptcha(emojiNumber: Int) {
        val captcha = _uiState.value.captcha ?: return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isCaptchaBusy = true, captchaError = null)

            try {
                val next = client.clickEmojiCaptcha(captcha.id, emojiNumber)

                if (next.isSolved) {
                    _uiState.value = _uiState.value.copy(isCaptchaBusy = false, captcha = null, captchaPicks = 0)
                    publish(next.solved)
                } else {
                    _uiState.value = _uiState.value.copy(
                        isCaptchaBusy = false,
                        captcha = next,
                        captchaPicks = _uiState.value.captchaPicks + 1
                    )
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isCaptchaBusy = false,
                    captchaError = e.message ?: "Капча не принята, попробуйте ещё раз"
                )
            }
        }
    }

    /** Взять другую капчу: прежняя уже «испорчена» неверным выбором. */
    fun refreshCaptcha() {
        val draft = pendingDraft ?: return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isCaptchaBusy = true, captchaError = null, captchaPicks = 0)

            try {
                val captcha = client.requestEmojiCaptcha(draft.boardId, draft.threadNum ?: threadNum)
                _uiState.value = _uiState.value.copy(isCaptchaBusy = false, captcha = captcha)
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isCaptchaBusy = false,
                    captchaError = e.message ?: "Не удалось получить другую капчу"
                )
            }
        }
    }

    /** Капча отклонена: пост не отправляем, черновик забываем. */
    fun cancelCaptcha() {
        pendingDraft = null
        _uiState.value = _uiState.value.copy(captcha = null, captchaError = null, captchaPicks = 0)
    }

    private fun publish(captchaId: String?) {
        val draft = pendingDraft ?: return
        pendingDraft = null

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isPosting = true, postError = null, postedNum = null)

            try {
                val result = client.post(draft, emojiCaptchaId = captchaId)
                _uiState.value = _uiState.value.copy(isPosting = false, postedNum = result.num ?: threadNum)
                loadPosts(silent = true)
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isPosting = false,
                    postError = e.message ?: "Не удалось отправить пост"
                )
            }
        }
    }

    fun consumePostResult() {
        _uiState.value = _uiState.value.copy(postError = null, postedNum = null)
    }

    /**
     * Сохранить весь тред в архив: посты, исходники и превью. Перед сборкой
     * перечитываем тред, чтобы в архив попали и ответы, пришедшие за время просмотра.
     */
    fun saveThread(boardName: String = "", threadSubject: String = "") {
        if (_uiState.value.archiveState is ThreadArchiveState.Saving) return
        _uiState.value = _uiState.value.copy(archiveState = ThreadArchiveState.Saving())

        viewModelScope.launch {
            try {
                val fresh = try {
                    client.getThreadPosts(boardId, threadNum)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                val posts = fresh?.takeIf { it.isNotEmpty() } ?: _uiState.value.posts
                if (posts.isEmpty()) {
                    _uiState.value = _uiState.value.copy(
                        archiveState = ThreadArchiveState.Failed("Тред пуст: сохранять нечего")
                    )
                    return@launch
                }

                val manifest = ThreadArchiveManifest(
                    boardId = boardId,
                    boardName = boardName,
                    threadNum = threadNum,
                    threadSubject = threadSubject,
                    savedAtMillis = System.currentTimeMillis(),
                    posts = posts
                )
                val result = archiver.saveThread(manifest) { downloaded, total ->
                    // Прогресс приходит из IO-потока архиватора: update атомарен и
                    // не теряет параллельные обновления опроса треда.
                    _uiState.update {
                        it.copy(archiveState = ThreadArchiveState.Saving(downloaded, total))
                    }
                }
                _uiState.value = _uiState.value.copy(
                    archiveState = when (result) {
                        is ThreadArchiveSaveResult.Saved -> ThreadArchiveState.Saved(result)
                        is ThreadArchiveSaveResult.Failed -> ThreadArchiveState.Failed(result.message)
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    archiveState = ThreadArchiveState.Failed(e.message ?: "Не удалось сохранить тред")
                )
                client.log().failure("Тред /$boardId/$threadNum", "не удалось сохранить архив", e)
            }
        }
    }

    /** Итог сохранения показан снэкбаром — возвращаем кнопку в исходное состояние. */
    fun consumeArchiveResult() {
        when (_uiState.value.archiveState) {
            is ThreadArchiveState.Saved, is ThreadArchiveState.Failed ->
                _uiState.value = _uiState.value.copy(archiveState = ThreadArchiveState.Idle)

            else -> Unit
        }
    }

    /**
     * Опрос треда: тихо перечитывает посты, пока экран открыт, и отдаёт наружу
     * номера появившихся ответов на мои посты.
     *
     * [mine] и [myPosts] — лямбды, а не готовые наборы: набор моих постов растёт
     * посреди сессии (я отвечаю в открытом треде), и опрос должен видеть актуальное.
     * Интервал — [firstDelayMs] на первом опросе (пользователь только что зашёл,
     * ждать нечего) и [intervalMs] дальше. Ошибки сети не роняют экран: тихая
     * перезагрузка просто пропускается до следующего тика.
     */
    suspend fun pollReplies(
        mine: () -> Set<Int>,
        myPosts: () -> Set<Int>,
        intervalMs: Long = POLL_INTERVAL_MS,
        firstDelayMs: Long = FIRST_POLL_DELAY_MS,
        onReplies: suspend (List<ReplyHit>) -> Unit
    ) {
        var delayMs = firstDelayMs
        while (true) {
            delay(delayMs)
            delayMs = intervalMs

            val targets = mine()
            if (targets.isEmpty()) continue
            if (!refreshSilently()) continue

            val fresh = detectReplies(_uiState.value.posts, targets, myPosts())
            if (fresh.isNotEmpty()) onReplies(fresh)
        }
    }

    /** Тихая перезагрузка без спиннера: список остаётся на экране. true — если удалась. */
    private suspend fun refreshSilently(): Boolean = try {
        val posts = client.getThreadPosts(boardId, threadNum)
        if (posts.isNotEmpty()) {
            _uiState.value = _uiState.value.copy(posts = posts, isLoading = false, error = null)
        }
        true
    } catch (e: Exception) {
        client.log().failure("Тред /$boardId/$threadNum", "опрос не удался", e)
        false
    }

    companion object {
        /** Как часто перечитывать тред, пока он открыт. */
        const val POLL_INTERVAL_MS = 30_000L

        /** Первый опрос — почти сразу: на только что открытом треде ждать нечего. */
        const val FIRST_POLL_DELAY_MS = 1_500L
    }
}
