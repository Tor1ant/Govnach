package com.github.tor1ant.govnach.ui.notify

import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/**
 * Уведомления на desktop — через системный трей.
 *
 * AWT не умеет показывать «тост» без иконки в трее, поэтому при первом уведомлении
 * в трее появляется иконка приложения: её же пользователь видит в панели задач.
 * Windows сам рисует всплывающее окно из [TrayIcon.displayMessage] и сам гасит его.
 *
 * Всё, что трогает AWT, идёт в поток диспетчера событий: `SystemTray` не потокобезопасен,
 * а зовут нас из фоновой корутины опроса.
 */
class DesktopNotifier(
    /** Кадры иконки для трея: те же, что у окна (`desktopApp/icons/window-<N>.png`). */
    private val iconDir: File? = defaultIconDir()
) : PlatformNotifier {

    private val trayIcon = ConcurrentHashMap<String, TrayIcon>()

    /**
     * Последнее уведомление по треду. Иконка в трее создаётся один раз на тред,
     * а слушатель клика вешается при создании — поэтому он читает актуальную
     * запись отсюда, а не захваченный при создании объект.
     */
    private val latest = ConcurrentHashMap<String, ReplyNotification>()
    private var handler: ((ReplyNotification) -> Unit)? = null

    override fun isAvailable(): Boolean = try {
        SystemTray.isSupported()
    } catch (e: Throwable) {
        // Headless (CI, серверный запуск) — уведомлений просто не будет.
        false
    }

    override fun show(notification: ReplyNotification) {
        if (!isAvailable()) return

        onEdt {
            val tray = trayOrNull() ?: return@onEdt
            latest[notification.threadKey] = notification
            val icon = trayIcon.getOrPut(notification.threadKey) {
                // Третий аргумент — меню по правому клику; пустое меню, потому что действий нет.
                val created = TrayIcon(trayImage(), "Govnach", null)
                created.isImageAutoSize = true
                // Клик по уведомлению тоже открывает тред — на Windows это основной путь.
                created.addActionListener { openOnClick(notification.threadKey) }
                tray.add(created)
                created
            }
            icon.displayMessageSafely(notification.title, notification.text)
        }
    }

    override fun cancel(threadKey: String) {
        if (!isAvailable()) return
        onEdt {
            latest.remove(threadKey)
            trayIcon.remove(threadKey)?.let { icon ->
                trayOrNull()?.remove(icon)
            }
        }
    }

    override fun cancelAll() {
        if (!isAvailable()) return
        onEdt {
            val tray = trayOrNull()
            trayIcon.forEach { (_, icon) -> tray?.remove(icon) }
            trayIcon.clear()
            latest.clear()
        }
    }

    override fun setOnOpenThread(handler: (ReplyNotification) -> Unit) {
        this.handler = handler
    }

    private fun openOnClick(threadKey: String) {
        latest[threadKey]?.let { handler?.invoke(it) }
    }

    /** Трей берём лениво: пока уведомлений нет, иконка в панели задач не нужна. */
    private fun trayOrNull(): SystemTray? = try {
        SystemTray.getSystemTray()
    } catch (e: Throwable) {
        null
    }

    private fun TrayIcon.displayMessageSafely(title: String, text: String) {
        try {
            displayMessage(title, text, TrayIcon.MessageType.INFO)
        } catch (e: Throwable) {
            // Windows иногда отказывает (трей занят, уведомления выключены в ОС).
        }
    }

    /** Самый крупный кадр иконки: трей сам уменьшит его под свой размер. */
    private fun trayImage(): BufferedImage {
        val dir = iconDir
        if (dir != null) {
            val frames = WINDOW_ICON_SIZES
                .map { dir.resolve("window-$it.png") }
                .filter(File::isFile)
                .mapNotNull { file -> runCatching { ImageIO.read(file) }.getOrNull() }
                .sortedByDescending { it.width }

            frames.firstOrNull()?.let { return it }
        }

        // Иконки нет (запуск не из проекта) — рисуем простой тёмный квадрат.
        return BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
    }

    private fun onEdt(block: () -> Unit) {
        try {
            java.awt.EventQueue.invokeLater(block)
        } catch (e: Throwable) {
            // Диспетчер событий недоступен — уведомление не покажем, но опрос продолжается.
        }
    }

    private companion object {
        /** Кадры, которые рисует `tools/gen_desktop_icons.py`; берём самый крупный. */
        val WINDOW_ICON_SIZES = listOf(64, 48, 40, 32, 24, 20, 16)

        /**
         * Папка иконок. Системное свойство ставит и desktopApp (jvmArgs), и IDE;
         * иначе пробуем пути от рабочей директории, как в `main.kt`.
         */
        fun defaultIconDir(): File? {
            System.getProperty("govnach.iconDir")?.let(::File)?.let { if (it.isDirectory) return it }
            return listOf("desktopApp/icons", "icons").map(::File).firstOrNull(File::isDirectory)
        }
    }
}

actual fun platformNotifier(): PlatformNotifier = DesktopNotifier()
