package com.github.tor1ant.govnach.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.ui.media.FileKind
import com.github.tor1ant.govnach.ui.media.FileMetaLine
import com.github.tor1ant.govnach.ui.media.FileThumb
import com.github.tor1ant.govnach.ui.media.MediaPaths
import com.github.tor1ant.govnach.ui.media.MediaViewer
import com.github.tor1ant.govnach.ui.media.MediaViewerRequest
import com.github.tor1ant.govnach.ui.media.PlatformMediaOpener
import com.github.tor1ant.govnach.ui.media.formatSizeKb
import com.github.tor1ant.govnach.ui.media.kind
import com.github.tor1ant.govnach.ui.media.mediaPlatformContext
import com.github.tor1ant.govnach.archive.ThreadArchiver
import com.github.tor1ant.govnach.ui.model.ThreadViewModel
import com.github.tor1ant.govnach.ui.model.ThreadArchiveState
import com.github.tor1ant.govnach.ui.model.ReplyTracker
import com.github.tor1ant.govnach.ui.model.detectReplies
import com.github.tor1ant.govnach.ui.model.repliesMessage
import com.github.tor1ant.govnach.ui.model.unseenReplies
import com.github.tor1ant.govnach.ui.util.htmlToPlainText
import com.github.tor1ant.govnach.client.Client
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.openapitools.client.models.Board
import org.openapitools.client.models.FileModel
import org.openapitools.client.models.Post

/**
 * Тред: посты от ОП-поста до последнего плюс композер ответа.
 * Открыть его можно с экрана доски.
 *
 * Доски категории «Взрослым» ничем не отличаются от остальных: тред грузится сразу,
 * композер доступен по общему правилу доски (`enable_posting`), а превью файлов
 * показываются без размытия.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ThreadScreen(
    board: Board,
    threadNum: Int,
    threadSubject: String = "",
    onBack: () -> Unit
) {
    val boardId = board.id
    val mediaOpener: PlatformMediaOpener = koinInject()
    val mediaContext = mediaPlatformContext
    val client: Client = koinInject()
    val archiver: ThreadArchiver = koinInject()
    val replyTracker: ReplyTracker = koinInject()
    val viewModel = remember(boardId, threadNum) {
        ThreadViewModel(client, archiver, boardId = boardId, threadNum = threadNum)
    }
    val uiState by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    // Позиция ленты: кнопки прокрутки справа листают именно её, а не всю страницу.
    val listState = rememberLazyListState()
    // Шорткат в шапке листает ленту — ему нужна своя область жизни корутины.
    val scope = rememberCoroutineScope()
    // Какой якорь показать следующим: повторный клик ведёт к следующему своему посту.
    var anchorIndex by remember(boardId, threadNum) { mutableStateOf(0) }

    var comment by remember(boardId, threadNum) { mutableStateOf("") }
    val commentFocus = remember { FocusRequester() }
    // Композер скрыт, пока его не откроют: он занимал нижнюю треть экрана и закрывал ленту.
    // Открывают его кнопка «ответить в тред» в шапке или клик по номеру поста.
    var composerOpen by remember(boardId, threadNum) { mutableStateOf(false) }

    // Мои посты в этом треде: ответы на них подсвечиваются и считаются ответами мне.
    val trackedThreads by replyTracker.threads.collectAsState()
    val trackedThread = trackedThreads.firstOrNull { it.board.id == boardId && it.threadNum == threadNum }
    val myPostNums = remember(trackedThread) { trackedThread?.postNums.orEmpty().toSet() }

    // Прочитанные посты: всё, что уже показано пользователю или было в треде до моего поста.
    // Без этого первый же опрос объявил бы новыми все старые ответы.
    val seenNums = remember(trackedThread) { trackedThread?.seenNums.orEmpty().toSet() }

    // Опрос живёт долго, а его лямбда захватывает значения один раз — поэтому читаем
    // актуальные наборы из rememberUpdatedState, иначе новый мой пост не подхватится.
    val myPostNumsState = rememberUpdatedState(myPostNums)
    val seenNumsState = rememberUpdatedState(seenNums)

    // Ответы, на которые уже уведомили в этой сессии экрана: чтобы не повторяться между опросами.
    var notifiedNums by remember(boardId, threadNum) { mutableStateOf<Set<Int>>(emptySet()) }

    val replies = remember(uiState.posts, myPostNums) {
        detectReplies(uiState.posts, mine = myPostNums, myPosts = myPostNums)
    }
    val replyNums = remember(replies) { replies.map { it.replyNum }.toSet() }

    // Ответы на мои ответы: мои посты, на которые кто-то (в том числе я сам) ответил.
    // Отдельный набор нужен для шортката — «покажи, что мне ответили на мои же реплики».
    val myPostSet = remember(myPostNums) { myPostNums }
    val repliesToMyReplies = remember(uiState.posts, myPostSet) {
        // Цепочка второго уровня: пост отвечает на пост, который сам является ответом мне.
        val myReplyNums = replies.map { it.replyNum }.toSet() - myPostSet
        val targets = myReplyNums + myPostSet
        detectReplies(uiState.posts, mine = targets, myPosts = myPostSet)
            .filter { hit -> hit.targetNum in myReplyNums || hit.replyNum in myReplyNums }
    }
    // Куда ведёт кнопка «моё» в шапке: сначала ответы мне (включая ответы на мои
    // реплики), а если их нет — мои собственные посты. Раньше при отсутствии чужих
    // ответов кнопка просто исчезала, и найти себя в ленте было нечем.
    val myAnchors = remember(replies, repliesToMyReplies, myPostNums) {
        val answers = (replies.map { it.replyNum } + repliesToMyReplies.map { it.replyNum })
            .distinct()
            .filterNot { it in myPostNums }
            .sorted()

        if (answers.isNotEmpty()) answers else myPostNums.sorted()
    }

    // Опрос треда: без него новые ответы просто не появляются на экране.
    LaunchedEffect(boardId, threadNum) {
        viewModel.pollReplies(
            mine = { myPostNumsState.value },
            myPosts = { myPostNumsState.value }
        ) { hits ->
            val fresh = unseenReplies(hits, seenNumsState.value + notifiedNums)
            if (fresh.isNotEmpty()) {
                notifiedNums = notifiedNums + fresh.map { it.replyNum }
                val result = snackbarHostState.showSnackbar(
                    message = repliesMessage(fresh),
                    actionLabel = "показать",
                    withDismissAction = true,
                    duration = SnackbarDuration.Long
                )
                if (result == SnackbarResult.ActionPerformed) {
                    scrollToReplies(fresh.map { it.replyNum }, viewModel.uiState.value.posts, listState)
                }
            }
        }
    }

    // Ответ показан на экране — помечаем прочитанным, чтобы после перезахода не всплыл снова.
    LaunchedEffect(boardId, threadNum, replyNums) {
        if (replyNums.isNotEmpty()) replyTracker.markSeen(boardId, threadNum, replyNums)
    }

    // Открыли тред — всё непрочитанное из фонового опроса прочитано, уведомление снято.
    // Номер треда в ключе не нужен: достаточно того, что экран этого треда показан.
    LaunchedEffect(boardId, threadNum) {
        replyTracker.markAllRead(boardId, threadNum)
    }

    LaunchedEffect(boardId, threadNum) {
        viewModel.loadPosts()
    }

    // Просмотр медиа живёт поверх треда в собственном окне (на desktop — окне ОС),
    // а лента при этом остаётся на месте.
    var viewingFile: FileModel? by remember { mutableStateOf(null) }
    var playingFile: FileModel? by remember { mutableStateOf(null) }
    val mediaOverlayOpen = viewingFile != null || playingFile != null

    // На Android системный «назад» сначала закрывает просмотр медиа, а не выходит из треда.
    BackHandler(enabled = mediaOverlayOpen) {
        viewingFile = null
        playingFile = null
    }

    // ...затем скрывает открытый композер, и только после этого выходит из треда.
    BackHandler(enabled = !mediaOverlayOpen && composerOpen) {
        composerOpen = false
    }

    val threadClosed = uiState.posts.firstOrNull()?.closed?.let { it > 0 } ?: false
    val canReply = board.enablePosting && !threadClosed &&
        !uiState.isLoading && uiState.posts.isNotEmpty()
    val composerHint = when {
        !board.enablePosting -> "/$boardId/: постинг запрещён"
        threadClosed -> "Тред закрыт: отвечать нельзя"
        else -> null
    }

    LaunchedEffect(uiState.postedNum, uiState.postError) {
        when {
            uiState.postedNum != null -> {
                val postedNum = uiState.postedNum!!
                snackbarHostState.showSnackbar("Ответ опубликован: № $postedNum")
                // Отвечал ли я на свой же пост: тогда ответ не считается прочитанным,
                // иначе собственное сообщение терялось молча — ни бейджа, ни уведомления.
                val repliedToMine = comment
                    .let { text -> Regex(""">>(\d+)""").findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() } }
                    .firstOrNull { it in myPostNums } ?: 0
                // Посты, которые уже были в треде, сразу считаем прочитанными: иначе опрос
                // объявит «новыми» все ответы, пришедшие до моего поста.
                replyTracker.recordPost(
                    board = board,
                    threadNum = threadNum,
                    postNum = postedNum,
                    subject = threadSubject,
                    existingNums = uiState.posts.map { it.num },
                    replyToMyPost = repliedToMine
                )
                comment = ""
                viewModel.consumePostResult()
            }

            uiState.postError != null -> {
                snackbarHostState.showSnackbar(uiState.postError ?: "Не удалось отправить пост")
                viewModel.consumePostResult()
            }
        }
    }

    // Итог сохранения архива: снэкбар говорит, куда лёг файл и все ли вложения скачались.
    LaunchedEffect(uiState.archiveState) {
        when (val archiveState = uiState.archiveState) {
            is ThreadArchiveState.Saved -> {
                val result = archiveState.result
                val message = buildString {
                    append("Тред сохранён: ")
                    append(result.fileName)
                    if (result.failedFiles > 0) {
                        append(" · не скачано файлов: ")
                        append(result.failedFiles)
                    }
                }
                snackbarHostState.showSnackbar(message)
                viewModel.consumeArchiveResult()
            }

            is ThreadArchiveState.Failed -> {
                snackbarHostState.showSnackbar(archiveState.message)
                viewModel.consumeArchiveResult()
            }

            else -> Unit
        }
    }

    // Открыть композер из шапки — и сразу поставить в него фокус.
    fun openComposer() {
        if (canReply) composerOpen = true
    }

    // Клик по номеру поста: открыть композер, вставить кросспост и сфокусировать поле.
    fun replyTo(postNum: Int) {
        if (!canReply) return
        comment = appendCrosspost(comment, postNum)
        composerOpen = true
        commentFocus.requestFocus()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            AppTopBar(
                title = {
                    Column {
                        Text("/$boardId/$threadNum", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = threadSubject.ifEmpty { board.name },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = { BackButton(onClick = onBack) },
                actions = {
                    // Шорткат «моё»: ведёт к ответам мне, а если их нет — к моим постам.
                    // Повторные нажатия листают по кругу, чтобы добраться до каждого
                    // своего поста/ответа, а не застрять на первом.
                    if (myAnchors.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    val target = myAnchors[anchorIndex % myAnchors.size]
                                    anchorIndex = (anchorIndex + 1) % myAnchors.size
                                    scrollToReplies(listOf(target), uiState.posts, listState)
                                }
                            }
                        ) {
                            Text(
                                // «↩ 2» — есть ответы; «★ 1» — ответов нет, но есть мои посты.
                                text = if (myAnchors.any { it !in myPostNums }) {
                                    "↩ ${myAnchors.size}"
                                } else {
                                    "★ ${myAnchors.size}"
                                },
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                    // Композер скрыт по умолчанию, поэтому открыть его без ответа на конкретный пост
                    // можно только отсюда. Пока треда нет (или он закрыт) — не зовём впустую.
                    if (canReply && !composerOpen) {
                        TextButton(onClick = { openComposer() }) {
                            Text("ответить в тред", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    // Сохранение всего треда в архив — рядом с кнопкой ответа.
                    val archiveState = uiState.archiveState
                    TextButton(
                        onClick = {
                            viewModel.saveThread(
                                boardName = board.name,
                                threadSubject = threadSubject.ifEmpty { board.name }
                            )
                        },
                        enabled = archiveState !is ThreadArchiveState.Saving &&
                            !uiState.isLoading && uiState.posts.isNotEmpty()
                    ) {
                        if (archiveState is ThreadArchiveState.Saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (archiveState.totalFiles > 0) {
                                    "${archiveState.downloadedFiles}/${archiveState.totalFiles}"
                                } else {
                                    "…"
                                },
                                style = MaterialTheme.typography.labelLarge
                            )
                        } else {
                            Text("сохранить тред", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    ) {
                        when {
                            uiState.isLoading -> {
                                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                            }

                            uiState.error != null -> {
                                ErrorState(
                                    message = uiState.error ?: "Неизвестная ошибка",
                                    onRetry = { viewModel.loadPosts() }
                                )
                            }

                            else -> {
                                LazyColumn(
                                    state = listState,
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    items(uiState.posts, key = { it.num }) { post ->
                                        val isReplyToTracked = post.num in replyNums
                                        PostCard(
                                            post = post,
                                            onImageClick = { viewingFile = it },
                                            onVideoClick = { playingFile = it },
                                            onExternalClick = { file ->
                                                mediaOpener.openFile(
                                                    context = mediaContext,
                                                    file = file,
                                                    url = MediaPaths.src(file),
                                                    pageUrl = threadPageUrl(boardId, threadNum)
                                                )
                                            },
                                            onReplyTo = if (canReply) {
                                                { replyTo(post.num) }
                                            } else {
                                                null
                                            },
                                            isReplyToTrackedPost = isReplyToTracked,
                                            isMyPost = post.num in myPostNums
                                        )
                                    }
                                }
                            }
                        }

                        // Кнопки прокрутки поверх ленты: в длинном треде до нужного поста
                        // иначе пришлось бы тянуть пальцем/колесом весь тред. Стоят внизу
                        // справа — там под ними край последнего поста, а не середина текста.
                        if (listState.canScrollBackward || listState.canScrollForward) {
                            ThreadScrollButtons(
                                listState = listState,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 12.dp, bottom = 12.dp)
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = composerOpen,
                        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
                    ) {
                        PostingComposer(
                            board = board,
                            threadNum = threadNum,
                            comment = comment,
                            onCommentChange = { comment = it },
                            commentFocus = commentFocus,
                            enabled = canReply,
                            hint = composerHint,
                            isPosting = uiState.isPosting,
                            onClose = { composerOpen = false },
                            onSend = { draft -> viewModel.sendDraft(draft) }
                        )
                    }
                }

                // Просмотр медиа: на desktop открывается отдельное окно ОС, на Android —
                // панель поверх приложения. Контент в окне привязан к его краям.
                val viewing = viewingFile
                val playing = playingFile
                val openMedia = viewing ?: playing
                MediaViewer(
                    request = openMedia?.let { MediaViewerRequest(it, pageUrl = threadPageUrl(boardId, threadNum)) },
                    onDismiss = {
                        viewingFile = null
                        playingFile = null
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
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

private fun appendCrosspost(comment: String, postNum: Int): String {
    val reference = ">>$postNum "
    return if (comment.contains(reference.removeSuffix(" "))) comment else comment + reference
}

/**
 * Пролистать ленту к ответу на мой пост — по кнопке «показать» в уведомлении.
 * Индекс берём по текущему списку постов, а не по ключу в ленте: пост мог ещё
 * не отрисоваться, и тогда ключа в [LazyListState] просто нет.
 */
private suspend fun scrollToReplies(
    replyNums: List<Int>,
    posts: List<Post>,
    listState: LazyListState
) {
    val target = replyNums.minOrNull() ?: return
    val index = posts.indexOfFirst { it.num == target }
    if (index >= 0) listState.animateScrollToItem(index)
}

/** Страница треда на дваче: на неё уходит «открыть в браузере» из окна просмотра. */
private fun threadPageUrl(boardId: String, threadNum: Int): String =
    "https://2ch.hk/$boardId/res/$threadNum.html"

@Composable
fun PostCard(
    post: Post,
    onImageClick: (FileModel) -> Unit = {},
    onVideoClick: (FileModel) -> Unit = {},
    onExternalClick: (FileModel) -> Unit = {},
    onReplyTo: (() -> Unit)? = null,
    isReplyToTrackedPost: Boolean = false,
    /** Это мой собственный пост: выделяем фоном, чтобы находить себя в ленте. */
    isMyPost: Boolean = false,
    /** Индексы файлов, которых нет в сохранённом архиве: вместо превью показываем пометку. */
    unavailableFiles: Set<Int> = emptySet()
) {
    val isOp = post.parent == 0
    val comment = post.comment.htmlToPlainText()

    // Приоритет: ответ мне (важнее всего) → мой пост → ОП → обычный пост.
    val containerColor = when {
        isReplyToTrackedPost -> MaterialTheme.colorScheme.secondaryContainer
        isMyPost -> MaterialTheme.colorScheme.primaryContainer
        isOp -> MaterialTheme.colorScheme.surfaceContainerLow
        else -> MaterialTheme.colorScheme.surfaceContainerLowest
    }

    val border = when {
        isReplyToTrackedPost -> BorderStroke(2.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.6f))
        isMyPost -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        isOp -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        border = border
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "№ ${post.num}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = onReplyTo
                            ?.let { handler ->
                                Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable(onClick = handler)
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            }
                            ?: Modifier
                    )

                    val name = buildString {
                        append(post.name?.ifEmpty { null } ?: "Аноним")
                        post.trip?.ifEmpty { null }?.let { append(" $it") }
                    }

                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 8.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (post.sticky > 0 && isOp) {
                        Text(
                            text = " 📌",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    if (post.closed > 0 && isOp) {
                        Text(
                            text = " 🔒",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }

                    // Подпись, чтобы подсветка читалась однозначно, а не как «просто цвет».
                    if (isReplyToTrackedPost) {
                        Text(
                            text = "↩ ответ на ваш пост",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    } else if (isMyPost) {
                        // Мой пост в общем списке иначе не отличить от чужих.
                        Text(
                            text = "★ ваш пост",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }

                Text(
                    text = post.date,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val subject = post.subject?.ifEmpty { null }
            if (subject != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = subject,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }

            if (comment.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = comment,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            val files = post.files.orEmpty()
            if (files.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                PostMedia(
                    files = files,
                    onImageClick = onImageClick,
                    onVideoClick = onVideoClick,
                    onExternalClick = onExternalClick,
                    unavailableFiles = unavailableFiles
                )
            }

            val likes = post.likes ?: 0
            val dislikes = post.dislikes ?: 0
            if (likes != 0 || dislikes != 0) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "👍 $likes  👎 $dislikes",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun PostMedia(
    files: List<FileModel>,
    onImageClick: (FileModel) -> Unit,
    onVideoClick: (FileModel) -> Unit,
    onExternalClick: (FileModel) -> Unit,
    unavailableFiles: Set<Int> = emptySet()
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        files.forEachIndexed { index, file ->
            if (index in unavailableFiles) {
                Text(
                    text = "📎 ${file.displayname.ifEmpty { file.name }.htmlToPlainText()} — файл не сохранён в архиве",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@forEachIndexed
            }
            when (file.kind()) {
                FileKind.Image -> {
                    FileThumb(file = file, onClick = { onImageClick(file) })
                    FileMetaLine(file = file, extra = file.duration.orEmpty().ifEmpty { null })
                }

                FileKind.Video -> {
                    FileThumb(file = file, onClick = { onVideoClick(file) })
                    FileMetaLine(
                        file = file,
                        extra = buildString {
                            append("▶ video")
                            file.duration?.ifEmpty { null }?.let { append(" · $it") }
                        }
                    )
                }

                FileKind.Sticker -> {
                    FileThumb(file = file, onClick = { onImageClick(file) })
                    FileMetaLine(file = file, extra = "🃏 стикер")
                }

                FileKind.Audio, FileKind.Other -> {
                    TextButton(onClick = { onExternalClick(file) }) {
                        Text(
                            text = buildString {
                                append(if (file.kind() == FileKind.Audio) "🎵 " else "📎 ")
                                append(file.displayname.ifEmpty { file.name })
                                append(" · ")
                                append(formatSizeKb(file.propertySize))
                                file.duration?.ifEmpty { null }?.let { append(" · $it") }
                            },
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
