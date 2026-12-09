package com.github.tor1ant.govnach.ui.notify

import org.openapitools.client.models.Board

/**
 * Системное уведомление о новом ответе в отслеживаемом треде.
 *
 * [boardId], [threadNum] и [subject] нужны, чтобы по клику открыть именно этот тред,
 * а не просто развернуть приложение.
 */
data class ReplyNotification(
    /** Доска и тред — по клику приложение открывает именно их. */
    val board: Board,
    val threadNum: Int,
    val subject: String = "",
    /** Сколько новых ответов накопилось с прошлого показа. */
    val count: Int = 1,
    /** Последний ответ — его номер показываем в тексте. */
    val lastReplyNum: Int = 0,
    /** Все новые ответы — мои собственные (я ответил сам себе). */
    val mine: Boolean = false
) {
    val boardId: String get() = board.id

    val threadKey: String get() = "$boardId/$threadNum"

    val title: String
        get() = when {
            // Свой ответ не должен выглядеть как чужой — иначе непонятно, кто ответил.
            mine && count > 1 -> "Ваши ответы в треде: $count"
            mine -> "Ваш ответ в треде"
            count > 1 -> "Ответы на ваши посты: $count"
            else -> "Ответ на ваш пост"
        }

    val text: String
        get() = buildString {
            append("/$threadKey")
            if (subject.isNotBlank()) {
                append(" · ")
                append(subject)
            }
            if (lastReplyNum != 0) {
                append(" · № ")
                append(lastReplyNum)
            }
        }
}

/**
 * Показывает уведомления средствами ОС. Реализации: трей Windows на desktop,
 * NotificationManager на Android.
 *
 * Клик по уведомлению приходит в [onOpenThread] — приложение открывает тред.
 * Если ОС не даёт показывать уведомления (нет трея, отозвано разрешение),
 * методы просто ничего не делают: счётчики в панели трекера остаются источником правды.
 */
interface PlatformNotifier {
    /** true, если системные уведомления доступны прямо сейчас. */
    fun isAvailable(): Boolean

    fun show(notification: ReplyNotification)

    /** Снять уведомление треда: пользователь его прочитал. */
    fun cancel(threadKey: String)

    fun cancelAll()

    /**
     * Что делать по клику. Вызывается платформой из потока ОС, поэтому реализация
     * обязана сама позаботиться о переключении на UI-поток.
     */
    fun setOnOpenThread(handler: (ReplyNotification) -> Unit)
}

/** Фабрика для DI: AppModule собирает notifier платформы без platform-классов в commonMain. */
expect fun platformNotifier(): PlatformNotifier
