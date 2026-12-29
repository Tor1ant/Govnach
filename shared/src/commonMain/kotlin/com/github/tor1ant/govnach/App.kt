package com.github.tor1ant.govnach

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.tor1ant.govnach.ui.BoardScreen
import com.github.tor1ant.govnach.ui.ArchivedThreadScreen
import com.github.tor1ant.govnach.ui.ConsoleScreen
import com.github.tor1ant.govnach.ui.HomeScreen
import com.github.tor1ant.govnach.ui.NewThreadScreen
import com.github.tor1ant.govnach.ui.ReplyTrackerPanel
import com.github.tor1ant.govnach.ui.SavedThreadsScreen
import com.github.tor1ant.govnach.ui.StartupScreen
import com.github.tor1ant.govnach.ui.ThreadScreen
import com.github.tor1ant.govnach.ui.model.HomeViewModel
import com.github.tor1ant.govnach.ui.model.ReplyTracker
import com.github.tor1ant.govnach.ui.model.ReplyWatcher
import com.github.tor1ant.govnach.ui.notify.PlatformNotifier
import kotlinx.coroutines.launch
import com.github.tor1ant.govnach.ui.navigation.AppNavigator
import com.github.tor1ant.govnach.ui.navigation.AppRoute
import com.github.tor1ant.govnach.ui.navigation.rememberAppNavigator
import com.github.tor1ant.govnach.ui.theme.GovnachTheme
import com.github.tor1ant.govnach.ui.theme.ThemeState
import com.github.tor1ant.govnach.ui.theme.rememberThemeState
import org.koin.compose.koinInject

/**
 * Корень приложения: тема (светлая/тёмная) и текущий экран. Переключатель темы живёт
 * в шапке каждого экрана и берёт состояние из [GovnachTheme] через LocalThemeState.
 *
 * Поиск не отдельный экран: лупа в шапке раскрывает строку ввода прямо на месте.
 * На главной она ищет доски, на экране доски — треды этой доски, поэтому поиск
 * не меняет место в навигации.
 *
 * Пока главная загружает список досок впервые, открывается заставка с логотипом:
 * пустой экран со спиннером при запуске заменяем на тот же знак, что и в иконке.
 * Дальше заставка не показывается — повторные загрузки (кнопка «повторить») идут
 * внутри главной.
 */
@Composable
fun App(
    navigator: AppNavigator = rememberAppNavigator(),
    themeState: ThemeState = rememberThemeState()
) {
    val homeViewModel: HomeViewModel = koinInject()
    val homeState by homeViewModel.uiState.collectAsState()
    val replyTracker: ReplyTracker = koinInject()
    val trackedThreads by replyTracker.threads.collectAsState()
    val replyWatcher: ReplyWatcher = koinInject()
    val notifier: PlatformNotifier = koinInject()
    val lastPoll by replyWatcher.lastPoll.collectAsState()
    val isPolling by replyWatcher.isPolling.collectAsState()

    // Фоновый опрос всех отслеживаемых тредов: работает всё время, пока приложение
    // запущено, а не только на открытом экране треда. Отменяется вместе с composition.
    LaunchedEffect(replyWatcher) {
        replyWatcher.run()
    }

    // Клик по системному уведомлению открывает именно тот тред.
    // Платформа зовёт обработчик из своего потока (AWT — не UI-поток Compose),
    // поэтому навигацию переводим в главный поток через coroutineScope.
    val appScope = rememberCoroutineScope()
    DisposableEffect(notifier, navigator) {
        notifier.setOnOpenThread { notification ->
            appScope.launch {
                replyTracker.markAllRead(notification.boardId, notification.threadNum)
                notifier.cancel(notification.threadKey)
                navigator.openThread(
                    board = notification.board,
                    threadNum = notification.threadNum,
                    threadSubject = notification.subject
                )
            }
        }
        onDispose { notifier.setOnOpenThread { } }
    }

    GovnachTheme(themeState) {
        // Тёмный фон — сразу под корнем: пока экран грузится, окно не мигает белым.
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            // Логотип на запуске, пока первый ответ списка досок ещё в пути. Ответ с ошибкой
            // заставку уже снимает: дальше главная сама покажет состояние «повторить».
            val startingUp = homeState.isLoading && homeState.boards.isEmpty() && homeState.error == null

            Box(modifier = Modifier.fillMaxSize()) {
                if (startingUp) {
                    StartupScreen()
                } else {
                    when (val route = navigator.currentRoute) {
                        AppRoute.Home -> HomeScreen(
                            onBoardClick = { board -> navigator.openBoard(board) },
                            onConsoleClick = { navigator.openConsole() },
                            onSavedThreadsClick = { navigator.openSavedThreads() }
                        )

                        AppRoute.Console -> ConsoleScreen(onBack = { navigator.back() })

                        AppRoute.SavedThreads -> SavedThreadsScreen(
                            onOpenArchive = { archivePath -> navigator.openArchivedThread(archivePath) },
                            onBack = { navigator.back() }
                        )

                        is AppRoute.ArchivedThread -> ArchivedThreadScreen(
                            archivePath = route.archivePath,
                            onBack = { navigator.back() }
                        )

                        is AppRoute.Board -> BoardScreen(
                            board = route.board,
                            onThreadClick = { thread ->
                                navigator.openThread(
                                    board = route.board,
                                    threadNum = thread.num,
                                    threadSubject = thread.subject.orEmpty()
                                )
                            },
                            onNewThreadClick = { navigator.openNewThread(route.board) },
                            onBack = { navigator.back() }
                        )

                        is AppRoute.NewThread -> NewThreadScreen(
                            board = route.board,
                            onCreated = { threadNum, subject ->
                                navigator.replaceWithThread(
                                    board = route.board,
                                    threadNum = threadNum,
                                    threadSubject = subject.orEmpty()
                                )
                            },
                            onBack = { navigator.back() }
                        )

                        is AppRoute.Thread -> ThreadScreen(
                            board = route.board,
                            threadNum = route.threadNum,
                            threadSubject = route.threadSubject,
                            onBack = { navigator.back() }
                        )
                    }
                }

                // Справа внизу — трекер тредов, где пользователь оставил ответ.
                // На экране треда поднимаем панель над кнопками прокрутки справа.
                if (!startingUp) {
                    val inThread = navigator.currentRoute is AppRoute.Thread
                    ReplyTrackerPanel(
                        threads = trackedThreads,
                        onOpenThread = { item ->
                            // Открыли тред — непрочитанное в нём прочитано, уведомление снято.
                            replyTracker.markAllRead(item.board.id, item.threadNum)
                            notifier.cancel("${item.board.id}/${item.threadNum}")
                            navigator.openThread(
                                board = item.board,
                                threadNum = item.threadNum,
                                threadSubject = item.subject
                            )
                        },
                        onRemove = { item -> replyTracker.remove(item.board.id, item.threadNum) },
                        lastPoll = lastPoll,
                        isPolling = isPolling,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = if (inThread) 170.dp else 12.dp)
                    )
                }
            }
        }
    }
}
