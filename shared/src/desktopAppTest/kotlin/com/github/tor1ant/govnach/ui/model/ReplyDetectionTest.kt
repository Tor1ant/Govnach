package com.github.tor1ant.govnach.ui.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.openapitools.client.models.Post

/**
 * Ответы на мои посты в треде: подсветка и уведомления.
 *
 * Проверяем чистые функции из [ReplyDetection]: экран только рисует по их результату.
 * Регрессия здесь — это «подсветка не появилась», «подсветилось чужое» или
 * «уведомление о старом ответе после своего поста».
 */
class ReplyDetectionTest {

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

    @Test
    fun explicitParentCountsAsReply() {
        val posts = listOf(post(100), post(101, parent = 100))

        assertEquals(100, posts[1].repliesTo(setOf(100)))
    }

    @Test
    fun crosspostInTextCountsAsReply() {
        // Двач отдаёт кросспост ссылкой; в plain text это >>123.
        val reply = post(101, comment = """<a href="/b/res/100.html#100">&gt;&gt;100</a> согласен""")

        assertEquals(100, reply.repliesTo(setOf(100)))
    }

    @Test
    fun threadNumberInsideHrefIsNotAReply() {
        // Без учёта #номер каждый пост в треде считался бы ответом на ОП.
        val post = post(101, comment = """<a href="/b/res/100.html#555">&gt;&gt;555</a>""")

        assertNull(post.repliesTo(setOf(100)))
    }

    @Test
    fun replyToSomethingElseIsIgnored() {
        assertNull(post(101, parent = 555).repliesTo(setOf(100)))
        assertNull(post(101, comment = ">>555").repliesTo(setOf(100)))
    }

    @Test
    fun nothingTrackedMeansNoReplies() {
        val posts = listOf(post(100), post(101, parent = 100))

        assertTrue(detectReplies(posts, mine = emptySet(), myPosts = emptySet()).isEmpty())
    }

    @Test
    fun myOwnRepliesToMyOwnPostsAreDetectedAndNotified() {
        // Пользователь ответил на свой же пост и ушёл в другой тред: подсветить надо,
        // и уведомить тоже — иначе собственный ответ теряется молча.
        val posts = listOf(post(100), post(101, parent = 100))
        val hits = detectReplies(posts, mine = setOf(100), myPosts = setOf(100, 101))

        assertEquals(1, hits.size)
        assertTrue(hits.single().fromMe)

        val unseen = unseenReplies(hits, seen = emptySet())
        assertEquals(listOf(101), unseen.map { it.replyNum }, "свой ответ тоже уведомление")
    }

    @Test
    fun myOwnReplyIsSilentOnceSeen() {
        // Но пока тред открыт, свой ответ сразу помечается прочитанным — и не всплывает.
        val posts = listOf(post(100), post(101, parent = 100))
        val hits = detectReplies(posts, mine = setOf(100), myPosts = setOf(100, 101))

        assertTrue(unseenReplies(hits, seen = setOf(101)).isEmpty())
    }

    @Test
    fun replyingToMyOwnReplyCounts() {
        // Ответил на свой пост, потом ответил на свой ответ — обе цепочки под контролем.
        val posts = listOf(
            post(100),
            post(101, parent = 100),
            post(102, parent = 101)
        )
        val hits = detectReplies(posts, mine = setOf(100, 101), myPosts = setOf(100, 101))

        assertEquals(listOf(101, 102), hits.map { it.replyNum })
        assertEquals(listOf(100, 101), hits.map { it.targetNum })
    }

    @Test
    fun baselineSuppressesRepliesThatExistedBeforeMyPost() {
        // Ответ был в треде до моего поста — он не новый, уведомлять о нём нельзя.
        val hits = detectReplies(
            posts = listOf(post(100), post(150), post(151, parent = 150)),
            mine = setOf(150),
            myPosts = setOf(150)
        )

        val seen = setOf(100, 150, 151) // baseline, записанный при отправке
        assertTrue(unseenReplies(hits, seen).isEmpty())
    }

    @Test
    fun onlyUnseenForeignRepliesAreNotified() {
        val hits = detectReplies(
            posts = listOf(
                post(100),
                post(150, parent = 100),
                post(151, parent = 100)
            ),
            mine = setOf(100),
            myPosts = setOf(100)
        )

        val unseen = unseenReplies(hits, seen = setOf(100, 150))
        assertEquals(listOf(151), unseen.map { it.replyNum })
    }

    @Test
    fun messageNamesBothNumbers() {
        val message = repliesMessage(listOf(ReplyHit(replyNum = 151, targetNum = 100, fromMe = false)))

        assertTrue("151" in message, "в уведомлении должен быть номер ответа: $message")
        assertTrue("100" in message, "в уведомлении должен быть номер моего поста: $message")
    }

    @Test
    fun messageCountsExtraReplies() {
        val message = repliesMessage(
            listOf(
                ReplyHit(151, 100, false),
                ReplyHit(152, 100, false)
            )
        )

        assertTrue("ещё 1" in message, "для нескольких ответов нужен счётчик: $message")
    }

    @Test
    fun earliestMentionedPostWins() {
        val post = post(151, comment = ">>101 и >>100")

        assertEquals(101, post.repliesTo(setOf(100, 101)))
    }
}
