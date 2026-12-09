package com.github.tor1ant.govnach.ui.model

import com.github.tor1ant.govnach.ui.util.htmlToPlainText
import org.openapitools.client.models.Post

/** Ответ на один из моих постов в треде. */
data class ReplyHit(
    /** Номер поста-ответа (тот, что подсвечиваем). */
    val replyNum: Int,
    /** Номер моего поста, на который ответили. */
    val targetNum: Int,
    /** Ответил ли я сам: свой ответ тоже считается, но о нём не уведомляем. */
    val fromMe: Boolean
)

/**
 * Ссылка на пост в тексте комментария. Двач отдаёт её как `<a href="/b/res/123.html#456">&gt;&gt;456</a>`,
 * а в [htmlToPlainText] она превращается в `>>456`. Берём только конец ссылки — `#456`,
 * иначе номер треда в `href` дал бы ложное срабатывание на каждый пост в треде.
 */
private val POST_REFERENCE_REGEX = Regex(""">>(\d+)""")

/**
 * Отвечает ли [post] на один из постов [targets].
 *
 * Ответ на дваче — это либо явный `parent` (клик по номеру поста), либо кросспост `>>123`
 * в тексте. Второй способ основной у людей, и одного `parent` мало: пост с кросспостом
 * в `parent` не попадает. Возвращает **самый ранний** упомянутый мой пост, чтобы в
 * уведомлении был осмысленный адресат.
 */
fun Post.repliesTo(targets: Set<Int>): Int? {
    if (targets.isEmpty() || parent == 0 && comment.isNullOrEmpty()) return null
    if (parent in targets) return parent

    val text = comment.orEmpty().htmlToPlainText()
    return POST_REFERENCE_REGEX.findAll(text)
        .mapNotNull { match -> match.groupValues[1].toIntOrNull() }
        .firstOrNull { it in targets }
}

/**
 * Все ответы на мои посты [mine] в [posts]. [myPosts] — номера постов, которые я написал
 * в этом треде: ответы на них тоже ответы на меня.
 */
fun detectReplies(posts: List<Post>, mine: Set<Int>, myPosts: Set<Int>): List<ReplyHit> {
    if (mine.isEmpty()) return emptyList()

    return posts.mapNotNull { post ->
        val target = post.repliesTo(mine) ?: return@mapNotNull null
        ReplyHit(replyNum = post.num, targetNum = target, fromMe = post.num in myPosts)
    }
}

/**
 * Ответы, о которых стоит уведомить: ещё не показанные ([seen]).
 *
 * Свои ответы тоже проходят: если я ответил на свой же пост и ушёл в другой тред,
 * это ровно такой же «ответ на мой пост», как и чужой, — а пропустить его молча
 * значит потерять сообщение. Пока экран треда открыт, свои ответы гасит [seen]:
 * их сразу помечают прочитанными, и уведомления не будет.
 */
fun unseenReplies(hits: List<ReplyHit>, seen: Set<Int>): List<ReplyHit> =
    hits.filter { it.replyNum !in seen }

/** Ответы, о которых стоит уведомить пользователя вне открытого треда. */
fun notificationReplies(hits: List<ReplyHit>): List<ReplyHit> = hits

/** Текст снекбара: номер ответа и на какой мой пост он пришёл. */
fun repliesMessage(hits: List<ReplyHit>): String {
    val first = hits.firstOrNull() ?: return ""
    val head = "Ответ на ваш № ${first.targetNum}: № ${first.replyNum}"
    return if (hits.size > 1) "$head и ещё ${hits.size - 1}" else head
}
