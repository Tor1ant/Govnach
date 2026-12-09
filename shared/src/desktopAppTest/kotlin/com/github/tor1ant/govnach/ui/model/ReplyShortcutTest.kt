package com.github.tor1ant.govnach.ui.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.openapitools.client.models.Post

/**
 * Шорткат «перейти к ответам» в треде.
 *
 * Кнопка в шапке ведёт к объединению двух наборов: ответы на мои посты и ответы
 * на мои ответы. Второй набор — то, чего раньше не было: цепочка «мне ответили,
 * и на мою реплику тоже ответили» должна быть достижима одним нажатием.
 */
class ReplyShortcutTest {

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

    /**
     * Повторяет вычисление из ThreadScreen: прямые ответы мне + ответы на мои ответы,
     * без моих собственных постов. Дублируется здесь, потому что экранную лямбду
     * тестом не достать.
     */
    private fun shortcutTargets(posts: List<Post>, myPosts: Set<Int>): List<Int> {
        val direct = detectReplies(posts, mine = myPosts, myPosts = myPosts)
        val myReplyNums = direct.map { it.replyNum }.toSet() - myPosts
        val targets = myReplyNums + myPosts
        val secondLevel = detectReplies(posts, mine = targets, myPosts = myPosts)
            .filter { hit -> hit.targetNum in myReplyNums || hit.replyNum in myReplyNums }

        return (direct.map { it.replyNum } + secondLevel.map { it.replyNum })
            .distinct()
            .filterNot { it in myPosts }
            .sorted()
    }

    @Test
    fun directReplyToMyPostIsAShortcutTarget() {
        val posts = listOf(post(100), post(101, parent = 100))

        assertEquals(listOf(101), shortcutTargets(posts, myPosts = setOf(100)))
    }

    @Test
    fun replyToMyReplyIsAlsoAShortcutTarget() {
        // 100 — мой пост, 101 — чужой ответ мне, 102 — ответ на 101 (тоже мне).
        val posts = listOf(
            post(100),
            post(101, parent = 100),
            post(102, parent = 101)
        )

        val targets = shortcutTargets(posts, myPosts = setOf(100))

        assertEquals(listOf(101, 102), targets)
    }

    @Test
    fun crosspostReplyToMyReplyCounts() {
        // Ответ на мою реплику через кросспост в тексте, а не через parent.
        val posts = listOf(
            post(100),
            post(101, parent = 100),
            post(102, comment = ">>101 и вот тебе")
        )

        assertEquals(listOf(101, 102), shortcutTargets(posts, myPosts = setOf(100)))
    }

    @Test
    fun myOwnReplyDoesNotBecomeAShortcutTarget() {
        // Я сам ответил себе: в списке «к чему перейти» моего же поста быть не должно,
        // иначе кнопка ведёт туда, где я только что был.
        val posts = listOf(
            post(100),
            post(101, parent = 100)
        )

        val targets = shortcutTargets(posts, myPosts = setOf(100, 101))

        assertTrue(101 !in targets, "свой пост не цель перехода: $targets")
    }

    @Test
    fun noRepliesMeansNoShortcut() {
        val posts = listOf(post(100), post(101))

        assertTrue(shortcutTargets(posts, myPosts = setOf(100)).isEmpty())
    }

    @Test
    fun replyToSomeoneElseIsNotAShortcutTarget() {
        // 101 отвечает чужому 555 — меня это не касается.
        val posts = listOf(post(100), post(555), post(101, parent = 555))

        assertTrue(shortcutTargets(posts, myPosts = setOf(100)).isEmpty())
    }

    @Test
    fun shortcutTargetsAreUniqueAndSorted() {
        val posts = listOf(
            post(100),
            post(105, parent = 100),
            post(101, parent = 100),
            post(103, comment = ">>105")
        )

        val targets = shortcutTargets(posts, myPosts = setOf(100))

        assertEquals(targets.distinct(), targets, "без дублей")
        assertEquals(targets.sorted(), targets, "по возрастанию номера")
    }
}
