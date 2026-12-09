package com.github.tor1ant.govnach.ui.notify

import android.content.Context
import org.koin.core.context.GlobalContext

/**
 * Application context для платформенных фабрик без параметров.
 *
 * [platformNotifier] зовётся из `AppModule` без аргументов — так же, как
 * `platformMediaOpener()`. Context уже лежит в Koin (MainActivity регистрирует его
 * через `androidContext`), поэтому берём его оттуда, а не заводим глобальный статик.
 *
 * Если Koin ещё не поднят (превью, инструментальный тест), отдаём null — вызывающий
 * подставит no-op реализацию, и приложение не упадёт из-за уведомлений.
 */
internal fun androidAppContextOrNull(): Context? = try {
    GlobalContext.get().get<Context>()
} catch (e: Exception) {
    null
}
