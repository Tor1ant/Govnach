package com.github.tor1ant.govnach.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Логика кнопок прокрутки треда: шаг на экран и выбор крайнего поста для удержания.
 * Проверяется отдельно от Compose — от неё зависит, листается лента или «ничего не происходит».
 */
class ThreadScrollTest {

    @Test
    fun `шаг равен экрану минус перекрытие`() {
        // Вьюпорт 1000px, перекрытие 24px: соседний экран сшивается, а не режется ровно по границе.
        assertEquals(976f, screenScrollStep(viewportPx = 1000f, overlapPx = 24f))
    }

    @Test
    fun `шаг не проваливается ниже доли экрана`() {
        // Крошечный вьюпорт и огромное перекрытие: листать почти стоя нельзя.
        val step = screenScrollStep(viewportPx = 100f, overlapPx = 90f)

        // 60% от 100px. Сравнение с допуском: 0.6f в двоичном виде неточно.
        assertEquals(60f, step, 0.001f)
        assertTrue(step > 0f)
    }

    @Test
    fun `отрицательное перекрытие не увеличивает шаг`() {
        // Перекрытие приходит из плотности и не должно раздувать прокрутку больше экрана.
        assertEquals(500f, screenScrollStep(viewportPx = 500f, overlapPx = -40f))
    }

    @Test
    fun `без разложенной ленты шага нет`() {
        // Лента ещё не измерена: viewportSize.height == 0. Прокручивать нечего.
        assertEquals(0f, screenScrollStep(viewportPx = 0f, overlapPx = 24f))
        assertEquals(0f, screenScrollStep(viewportPx = -10f, overlapPx = 24f))
    }

    @Test
    fun `удержание вниз ведёт к последнему посту`() {
        assertEquals(9, edgeItemIndex(totalItems = 10, direction = 1))
    }

    @Test
    fun `удержание вверх ведёт к ОП-посту`() {
        assertEquals(0, edgeItemIndex(totalItems = 10, direction = -1))
    }

    @Test
    fun `в пустом треде прыгать некуда`() {
        // Иначе animateScrollToItem(0) на пустом списке показал бы пустой экран вместо ошибки.
        assertNull(edgeItemIndex(totalItems = 0, direction = 1))
        assertNull(edgeItemIndex(totalItems = 0, direction = -1))
    }

    @Test
    fun `близкий край прокручивается плавно`() {
        // Пара постов до края: анимация связывает кадры и не выглядит рывком.
        assertTrue(canAnimateJump(from = 3, to = 0, totalItems = 40))
        assertTrue(canAnimateJump(from = 0, to = 8, totalItems = 40))
    }

    @Test
    fun `далёкий край прокручивается мгновенно`() {
        // animateScrollToItem идёт кусками по 2500dp: на сотне постов это секунды мельтешения.
        assertFalse(canAnimateJump(from = 0, to = 99, totalItems = 100))
        assertFalse(canAnimateJump(from = 99, to = 0, totalItems = 100))
    }

    @Test
    fun `за пределами списка плавного прыжка нет`() {
        // Индексы приходят из layoutInfo: после перезагрузки треда они могут устареть.
        assertFalse(canAnimateJump(from = 0, to = 10, totalItems = 5))
        assertFalse(canAnimateJump(from = -1, to = 0, totalItems = 5))
        assertFalse(canAnimateJump(from = 0, to = 0, totalItems = 0))
    }
}