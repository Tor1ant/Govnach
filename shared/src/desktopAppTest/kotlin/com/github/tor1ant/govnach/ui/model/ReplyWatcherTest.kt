package com.github.tor1ant.govnach.ui.model

import com.github.tor1ant.govnach.client.Client
import com.github.tor1ant.govnach.ui.notify.PlatformNotifier
import com.github.tor1ant.govnach.ui.notify.ReplyNotification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.openapitools.client.apis.DefaultApi
import org.openapitools.client.models.Board
import org.openapitools.client.models.Post

/**
 * Фоновый опрос отслеживаемых тредов и непрочитанные ответы.
 *
 * Проверяем то, что реально решает судьбу уведомлений: что считается новым ответом,
 * что уходит в непрочитанное и о чём стоит дёргать ОС.
 */
class ReplyWatcherTest {

    private fun board(id: String = "b") = Board(
        id = id,
        name = id,
        category = "Разное",
        info = "",
        infoOuter = "",
        threadsPerPage = 10,
        bumpLimit = 500,
        maxPages = 10,
        defaultName = "Аноним",
        enableNames = true,
        enableTrips = true,
        enableSubject = false,
        enableSage = true,
        enableIcons = false,
        enableFlags = false,
        enableDices = false,
        enableShield = false,
        enableThreadTags = false,
        enablePosting = true,
        enableLikes = false,
        enableOekaki = false,
        fileTypes = listOf("jpg"),
        maxComment = 15_000,
        maxFilesSize = 40_960
    )

    private fun post(num: Int, parent: Int = 0, comment: String = "") = Post(
        num = num,
        parent = parent,
        board = "b",
        timestamp = 1_700_000_000,
        lasthit = 1_700_000_000,
        date = "01/01/26 00:00:00",
        comment = comment,
        views = 0,
        sticky = 0,
        endless = 0,
        closed = 0,
        banned = 0,
        op = 0
    )

    /** Трекер без диска: тесты не должны писать в java.util.prefs пользователя. */
    private class MemoryStore : ReplyTrackerStore {
        private var threads: List<TrackedThread> = emptyList()

        override fun load(): List<TrackedThread> = threads

        override fun save(threads: List<TrackedThread>) {
            this.threads = threads
        }
    }

    private class RecordingNotifier : PlatformNotifier {
        val shown = mutableListOf<ReplyNotification>()
        val cancelled = mutableListOf<String>()

        override fun isAvailable(): Boolean = true

        override fun show(notification: ReplyNotification) {
            shown += notification
        }

        override fun cancel(threadKey: String) {
            cancelled += threadKey
        }

        override fun cancelAll() = Unit

        override fun setOnOpenThread(handler: (ReplyNotification) -> Unit) = Unit
    }

    /** Клиент в тестах не ходит в сеть: все запросы идут через подменённый fetchPosts. */
    private fun offlineClient(): Client = Client(DefaultApi())

    private fun watcher(
        tracker: ReplyTracker,
        notifier: PlatformNotifier,
        posts: List<Post>
    ) = ReplyWatcher(
        client = offlineClient(),
        tracker = tracker,
        notifier = notifier,
        fetchPosts = { _, _ -> posts }
    )

    private fun trackedThread(
        postNums: List<Int>,
        seenNums: List<Int> = emptyList(),
        unreadNums: List<Int> = emptyList()
    ) = TrackedThread(
        board = board(),
        threadNum = 100,
        subject = "тема",
        postNums = postNums,
        seenNums = seenNums,
        unreadNums = unreadNums
    )

    @Test
    fun replyAfterMyPostIsNew() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        val thread = trackedThread(postNums = listOf(150), seenNums = listOf(100, 150))

        val fresh = w.freshReplies(thread, listOf(post(100), post(150), post(151, parent = 150)))

        assertEquals(listOf(151), fresh.map { it.replyNum })
    }

    @Test
    fun replyAlreadySeenIsNotNew() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        val thread = trackedThread(postNums = listOf(150), seenNums = listOf(100, 150, 151))

        val fresh = w.freshReplies(thread, listOf(post(100), post(150), post(151, parent = 150)))

        assertTrue(fresh.isEmpty(), "уже прочитанный ответ не должен считаться новым")
    }

    @Test
    fun replyAlreadyUnreadIsNotDuplicated() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        val thread = trackedThread(
            postNums = listOf(150),
            seenNums = listOf(100, 150),
            unreadNums = listOf(151)
        )

        val fresh = w.freshReplies(thread, listOf(post(100), post(150), post(151, parent = 150)))

        assertTrue(fresh.isEmpty(), "повторный проход не должен копить тот же ответ")
    }

    @Test
    fun crosspostInTextIsNew() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        val thread = trackedThread(postNums = listOf(150), seenNums = listOf(100, 150))

        val fresh = w.freshReplies(
            thread,
            listOf(post(100), post(150), post(160, comment = ">>150 согласен"))
        )

        assertEquals(listOf(160), fresh.map { it.replyNum })
    }

    @Test
    fun foreignReplyIsNotMarkedAsMine() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        val thread = trackedThread(postNums = listOf(150), seenNums = listOf(100, 150))

        val fresh = w.freshReplies(thread, listOf(post(100), post(150), post(151, parent = 150)))

        assertEquals(false, fresh.single().fromMe)
    }

    @Test
    fun myOwnReplyIsMarkedAsMine() {
        val w = watcher(ReplyTracker(MemoryStore()), RecordingNotifier(), emptyList())
        // 151 — мой же пост: ответил сам себе. Он уже прочитан (я его только что написал),
        // поэтому уведомления нет, но детект подсветки должен узнать в нём свой ответ.
        val thread = trackedThread(postNums = listOf(150, 151), seenNums = listOf(100, 150, 151))
        val posts = listOf(post(100), post(150), post(151, parent = 150))

        assertTrue(w.freshReplies(thread, posts).isEmpty(), "свой прочитанный ответ — не уведомление")

        val hits = detectReplies(posts, mine = thread.postNums.toSet(), myPosts = thread.postNums.toSet())
        assertEquals(true, hits.single().fromMe, "подсветка должна знать, что ответ мой")
    }

    @Test
    fun pollOnceRecordsUnreadAndNotifies() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        val notifier = RecordingNotifier()
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))

        watcher(tracker, notifier, listOf(post(100), post(150), post(151, parent = 150))).pollOnce()

        assertEquals(1, tracker.threads.value.single().unreadCount)
        assertEquals(1, notifier.shown.size)
        assertEquals(151, notifier.shown.single().lastReplyNum)
    }

    @Test
    fun pollOnceSkipsThreadsWithoutMyPosts() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        val notifier = RecordingNotifier()
        // Тред в трекере, но без номеров моих постов: ответов «мне» там быть не может.
        tracker.record(board(), threadNum = 100)

        watcher(tracker, notifier, listOf(post(100), post(101, parent = 100))).pollOnce()

        assertTrue(notifier.shown.isEmpty())
    }

    @Test
    fun pollOnceSurvivesFetchFailure() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        val notifier = RecordingNotifier()
        tracker.recordPost(board(), threadNum = 100, postNum = 150)

        val failing = ReplyWatcher(
            client = offlineClient(),
            tracker = tracker,
            notifier = notifier,
            fetchPosts = { _, _ -> throw IllegalStateException("сеть упала") }
        )

        // Не должно бросить: недоступный тред пропускается до следующего прохода.
        failing.pollOnce()

        assertTrue(notifier.shown.isEmpty())
    }

    @Test
    fun markAllReadClearsUnreadAndKeepsItSeen() {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))
        tracker.addUnread("b", 100, listOf(151))

        assertEquals(1, tracker.totalUnread())

        tracker.markAllRead("b", 100)

        val thread = tracker.threads.value.single()
        assertEquals(0, thread.unreadCount)
        assertTrue(151 in thread.seenNums, "прочитанный ответ должен попасть в seenNums")
    }

    @Test
    fun totalUnreadSumsAcrossThreads() {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150)
        tracker.recordPost(board(), threadNum = 200, postNum = 250)
        tracker.addUnread("b", 100, listOf(151, 152))
        tracker.addUnread("b", 200, listOf(251))

        assertEquals(3, tracker.totalUnread())
    }

    @Test
    fun notificationTextNamesThreadAndReply() {
        val notification = ReplyNotification(
            board = board(),
            threadNum = 100,
            subject = "тема",
            count = 2,
            lastReplyNum = 151
        )

        assertTrue("2" in notification.title, "в заголовке число ответов: ${notification.title}")
        assertTrue("/b/100" in notification.text, "в тексте тред: ${notification.text}")
        assertTrue("151" in notification.text, "в тексте номер ответа: ${notification.text}")
    }

    @Test
    fun singleReplyUsesSingularTitle() {
        val notification = ReplyNotification(board = board(), threadNum = 100, count = 1, lastReplyNum = 151)

        assertEquals("Ответ на ваш пост", notification.title)
    }

    @Test
    fun ownReplyUsesOwnTitle() {
        val single = ReplyNotification(board = board(), threadNum = 100, count = 1, mine = true)
        val many = ReplyNotification(board = board(), threadNum = 100, count = 3, mine = true)

        assertEquals("Ваш ответ в треде", single.title)
        assertEquals("Ваши ответы в треде: 3", many.title)
    }

    @Test
    fun pollRecordsWhatItChecked() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))

        val w = watcher(tracker, RecordingNotifier(), listOf(post(100), post(150), post(151, parent = 150)))
        w.pollOnce()

        val poll = w.lastPoll.value
        assertEquals(1, poll?.checked, "проход должен отчитаться, что проверил тред")
        assertEquals(0, poll?.failed)
        assertEquals(1, poll?.newReplies, "и сколько новых чужих ответов нашёл")
    }

    @Test
    fun pollCountsFailedThreads() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150)

        val w = ReplyWatcher(
            client = offlineClient(),
            tracker = tracker,
            notifier = RecordingNotifier(),
            fetchPosts = { _, _ -> throw IllegalStateException("нет сети") }
        )
        w.pollOnce()

        val poll = w.lastPoll.value
        assertEquals(0, poll?.checked)
        assertEquals(1, poll?.failed)
        assertEquals(true, poll?.allFailed, "единственный тред не прочитался — это «нет сети»")
    }

    @Test
    fun pollWithoutMyPostsIsNotAFailure() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        // Тред записан, но без номеров моих постов — опрашивать нечего.
        tracker.record(board(), threadNum = 100)

        val w = watcher(tracker, RecordingNotifier(), emptyList())
        w.pollOnce()

        val poll = w.lastPoll.value
        assertEquals(0, poll?.checked)
        assertEquals(0, poll?.failed, "нечего проверять — это не ошибка сети")
        assertEquals(false, poll?.allFailed)
    }

    @Test
    fun ownReplyIsNotifiedWhenThreadIsNotOpen() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        // 150 — мой пост. 151 — мой же ответ на него, но отправленный не из этого
        // приложения (или до переустановки), поэтому в postNums он не попал.
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))

        val notifier = RecordingNotifier()
        val w = watcher(tracker, notifier, listOf(post(100), post(150), post(151, parent = 150)))
        w.pollOnce()

        // Свой ответ — тоже ответ на мой пост: он должен дойти уведомлением,
        // иначе, уйдя из треда, я о нём просто не узнаю.
        assertEquals(1, w.lastPoll.value?.newReplies)
        assertEquals(1, notifier.shown.size)
        assertEquals(1, tracker.threads.value.single().unreadCount)
    }

    @Test
    fun ownReplyFromThisAppIsAlreadySeenAndSilent() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))
        // Ответ отправлен прямо из приложения и НЕ мне: recordPost считает его прочитанным.
        tracker.recordPost(board(), threadNum = 100, postNum = 151, existingNums = listOf(100, 150))

        val notifier = RecordingNotifier()
        watcher(tracker, notifier, listOf(post(100), post(150), post(151))).pollOnce()

        assertTrue(notifier.shown.isEmpty(), "свой пост не мне — не уведомление")
        assertEquals(0, tracker.threads.value.single().unreadCount)
    }

    @Test
    fun ownReplyToMyOwnPostFromThisAppIsUnread() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))
        // Ответил сам себе прямо из приложения: это ответ на мой пост, терять его нельзя.
        tracker.recordPost(
            board = board(),
            threadNum = 100,
            postNum = 151,
            existingNums = listOf(100, 150),
            replyToMyPost = 150
        )

        val thread = tracker.threads.value.single()
        assertEquals(1, thread.unreadCount, "ответ самому себе должен стать непрочитанным")
        assertEquals(listOf(151), thread.unreadNums)
    }

    @Test
    fun replyToSomeoneElseStaysRead() = runBlocking {
        val tracker = ReplyTracker(MemoryStore())
        tracker.recordPost(board(), threadNum = 100, postNum = 150, existingNums = listOf(100, 150))
        // replyToMyPost указывает на чужой пост — непрочитанным быть не должно.
        tracker.recordPost(
            board = board(),
            threadNum = 100,
            postNum = 151,
            existingNums = listOf(100, 150),
            replyToMyPost = 555
        )

        assertEquals(0, tracker.threads.value.single().unreadCount)
    }
}
