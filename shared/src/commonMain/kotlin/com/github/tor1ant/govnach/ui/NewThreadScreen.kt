package com.github.tor1ant.govnach.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.ui.model.NewThreadViewModel
import com.github.tor1ant.govnach.ui.model.ReplyTracker
import org.koin.compose.koinInject
import org.openapitools.client.models.Board

/**
 * Создание нового треда на доске: композер с обязательным файлом в ОП-посте.
 * Открывается кнопкой «+ новый тред» на экране доски.
 *
 * Доски категории «Взрослым» здесь ничем не отличаются: композер активен по общему
 * правилу доски (`enable_posting`), без подтверждений возраста.
 */
@Composable
fun NewThreadScreen(
    board: Board,
    onCreated: (threadNum: Int, subject: String?) -> Unit,
    onBack: () -> Unit
) {
    val client: Client = koinInject()
    val replyTracker: ReplyTracker = koinInject()
    val viewModel = remember(board.id) { NewThreadViewModel(client) }
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    var comment by remember(board.id) { mutableStateOf("") }
    val commentFocus = remember { FocusRequester() }

    val canPost = board.enablePosting
    val composerHint = if (!board.enablePosting) "/${board.id}/: постинг запрещён" else null

    LaunchedEffect(uiState.createdThread, uiState.postError) {
        when {
            uiState.createdThread != null -> {
                val threadNum = uiState.createdThread
                val subject = uiState.createdSubject

                snackbarHostState.showSnackbar("Тред создан: № $threadNum")
                if (threadNum != null) {
                    // В новом треде ОП-пост и есть мой пост: его номер = номер треда.
                    // Без этого ответы на свой ОП не подсвечивались бы до первого ответа.
                    replyTracker.recordPost(
                        board = board,
                        threadNum = threadNum,
                        postNum = threadNum,
                        subject = subject.orEmpty()
                    )
                }
                comment = ""
                viewModel.consumePostResult()

                if (threadNum != null) onCreated(threadNum, subject)
            }

            uiState.postError != null -> {
                snackbarHostState.showSnackbar(uiState.postError ?: "Не удалось создать тред")
                viewModel.consumePostResult()
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text("/${board.id}/ · новый тред", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = board.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = { BackButton(onClick = onBack) }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.TopCenter
            ) {
                Text(
                    text = "Двач не создаёт тред без файла: перетащите картинку или видео в композер ниже " +
                        "или выберите файл кнопкой 📎.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }

            PostingComposer(
                board = board,
                threadNum = null,
                comment = comment,
                onCommentChange = { comment = it },
                commentFocus = commentFocus,
                enabled = canPost,
                hint = composerHint,
                isPosting = uiState.isPosting,
                sendLabel = "Создать тред",
                onSend = { draft -> viewModel.sendDraft(draft) }
            )
        }

        uiState.captcha?.let { captcha ->
            EmojiCaptchaDialog(
                captcha = captcha,
                picks = uiState.captchaPicks,
                isBusy = uiState.isCaptchaBusy,
                error = uiState.captchaError,
                onEmojiClick = { index -> viewModel.clickCaptcha(index) },
                onRefresh = { viewModel.refreshCaptcha() },
                onCancel = { viewModel.cancelCaptcha() }
            )
        }
    }
}
