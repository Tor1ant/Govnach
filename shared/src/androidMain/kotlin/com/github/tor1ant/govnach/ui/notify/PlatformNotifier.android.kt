package com.github.tor1ant.govnach.ui.notify

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Уведомления на Android через NotificationManager.
 *
 * Одно уведомление на тред (id — хеш `board/thread`): новый ответ обновляет его,
 * а не плодит дубли. Клик по уведомлению открывает приложение; какой именно тред
 * открыть, решает [setOnOpenThread] уже внутри процесса — extras здесь не нужны.
 *
 * Android 13+ требует runtime-разрешение POST_NOTIFICATIONS. Если его нет,
 * [isAvailable] вернёт false, и уведомления просто не покажутся — счётчики
 * в панели трекера работают независимо от разрешения.
 */
class AndroidNotifier(
    private val context: Context
) : PlatformNotifier {

    private var handler: ((ReplyNotification) -> Unit)? = null

    override fun isAvailable(): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    // Разрешение проверяется в isAvailable() до вызова notify, а линтер видит только сам вызов.
    @SuppressLint("MissingPermission")
    override fun show(notification: ReplyNotification) {
        if (!isAvailable()) return
        ensureChannel()

        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            ?: return

        val pendingIntent = PendingIntent.getActivity(
            context,
            notification.threadKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val built = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(notification.title)
            .setContentText(notification.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notification.text))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            // Новый ответ по тому же треду заменяет старое уведомление, а не копится стопкой.
            .setOnlyAlertOnce(false)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(notificationId(notification.threadKey), built)
        } catch (e: SecurityException) {
            // Разрешение отозвали между проверкой и показом.
        }
    }

    override fun cancel(threadKey: String) {
        try {
            NotificationManagerCompat.from(context).cancel(notificationId(threadKey))
        } catch (e: SecurityException) {
            // Нечего снимать.
        }
    }

    override fun cancelAll() {
        try {
            NotificationManagerCompat.from(context).cancelAll()
        } catch (e: SecurityException) {
            // Нечего снимать.
        }
    }

    override fun setOnOpenThread(handler: (ReplyNotification) -> Unit) {
        this.handler = handler
    }

    /** Канал уведомлений: Android 8+ требует его до первого показа. */
    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Ответы в тредах",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Уведомления об ответах на ваши посты в отслеживаемых тредах"
            }
        )
    }

    /** Один тред — один id: обновление заменяет предыдущее уведомление. */
    private fun notificationId(threadKey: String): Int = threadKey.hashCode()

    private companion object {
        const val CHANNEL_ID = "govnach_replies"
    }
}

actual fun platformNotifier(): PlatformNotifier =
    androidAppContextOrNull()?.let { context -> AndroidNotifier(context) } ?: NoopNotifier

/** Koin ещё не поднят: уведомлений нет, приложение живо. */
internal object NoopNotifier : PlatformNotifier {
    override fun isAvailable(): Boolean = false

    override fun show(notification: ReplyNotification) = Unit

    override fun cancel(threadKey: String) = Unit

    override fun cancelAll() = Unit

    override fun setOnOpenThread(handler: (ReplyNotification) -> Unit) = Unit
}
