package com.github.tor1ant.govnach.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Кнопки прокрутки ленты треда: короткое нажатие листает на один экран,
 * удержание уводит в начало (ОП-пост) или в конец (последний пост).
 *
 * Короткое нажатие сдвигает именно на экран, а не к следующему посту: посты бывают
 * выше окна, и прокрутка «по постам» проскакивала бы текст внутри одного поста.
 * Шаг считается в пикселях ([screenScrollStep]) — так он одинаково работает
 * и на карточке в три строки, и на посте с картинкой во весь экран.
 *
 * Кнопка направления, куда листать уже некуда, гаснет и не ловит нажатия:
 * в самом начале треда «вверх» нечего листать, и нажатие не должно выглядеть
 * как «ничего не произошло».
 */
@Composable
fun ThreadScrollButtons(
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val canScrollUp = listState.canScrollBackward
    val canScrollDown = listState.canScrollForward

    // Экран целиком, но с перекрытием: строка на границе двух экранов остаётся видимой
    // и связанной с предыдущим кадром, иначе чтение идёт рывками.
    fun scrollByScreen(direction: Int) {
        scope.launch {
            val viewport = listState.layoutInfo.viewportSize.height.toFloat()
            val step = screenScrollStep(viewport, overlapPx = with(density) { SCROLL_OVERLAP.toPx() })
            if (step > 0f) listState.animateScrollBy(direction * step, animationSpec = tween(SCROLL_DURATION_MS))
        }
    }

    // Удержание: к краю треда. Ближний край прокручиваем плавно, дальний — сразу:
    // animateScrollToItem идёт кусками по 2500dp, и на длинном треде «прыжок в конец»
    // ехал бы секундами, показывая мельтешение постов. Удержание ждут мгновенным.
    fun jumpToEdge(direction: Int) {
        scope.launch {
            val index = edgeItemIndex(listState.layoutInfo.totalItemsCount, direction) ?: return@launch
            val from = listState.firstVisibleItemIndex
            if (canAnimateJump(from = from, to = index, totalItems = listState.layoutInfo.totalItemsCount)) {
                listState.animateScrollToItem(index)
            } else {
                listState.scrollToItem(index)
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ScrollButton(
            arrow = "↑",
            description = "Прокрутить вверх",
            longClickLabel = "В начало треда",
            enabled = canScrollUp,
            onClick = { scrollByScreen(-1) },
            onLongClick = { jumpToEdge(-1) }
        )
        ScrollButton(
            arrow = "↓",
            description = "Прокрутить вниз",
            longClickLabel = "В конец треда",
            enabled = canScrollDown,
            onClick = { scrollByScreen(1) },
            onLongClick = { jumpToEdge(1) }
        )
    }
}

/**
 * Одна круглая кнопка со стрелкой. Иконки не тянем — в проекте нет зависимости
 * на material-icons, а стрелка текстом совпадает с «←» в шапке.
 */
@Composable
private fun ScrollButton(
    arrow: String,
    description: String,
    longClickLabel: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(BUTTON_SIZE)
            // Тень и подложка: кнопка лежит поверх постов и должна читаться на любом тексте.
            .shadow(elevation = 3.dp, shape = CircleShape)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .semantics { contentDescription = description }
            .combinedClickable(
                enabled = enabled,
                onClickLabel = description,
                onLongClickLabel = longClickLabel,
                onClick = onClick,
                onLongClick = onLongClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = arrow,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

/**
 * Шаг прокрутки на один экран в пикселях: высота вьюпорта минус [overlapPx].
 *
 * Слишком большое перекрытие (крошечный вьюпорт, огромный отступ) сдвигало бы ленту
 * почти стоя, поэтому шаг не опускается ниже [MIN_STEP_RATIO] экрана. Нулевой или
 * отрицательный вьюпорт (лента ещё не разложена) даёт 0 — прокручивать нечего.
 */
internal fun screenScrollStep(viewportPx: Float, overlapPx: Float): Float {
    if (viewportPx <= 0f) return 0f

    val step = viewportPx - overlapPx.coerceAtLeast(0f)
    val minimum = viewportPx * MIN_STEP_RATIO
    return if (step < minimum) minimum else step
}

/**
 * Индекс крайнего элемента в направлении [direction]: `+1` — последний пост,
 * `-1` — первый. `null` — в списке пусто, прокручивать некуда.
 */
internal fun edgeItemIndex(totalItems: Int, direction: Int): Int? {
    if (totalItems <= 0) return null
    return if (direction > 0) totalItems - 1 else 0
}

/**
 * Стоит ли прокручивать прыжок к краю плавно. Плавно — только когда между текущим
 * и крайним постом не больше [ANIMATED_JUMP_LIMIT] элементов: столько animateScrollToItem
 * проходит за один кусок и не успевает превратиться в мельтешение. Дальше — мгновенно,
 * иначе удержание на длинном треде «едет» несколько секунд.
 */
internal fun canAnimateJump(from: Int, to: Int, totalItems: Int): Boolean {
    if (totalItems <= 0) return false
    if (from !in 0 until totalItems) return false
    if (to !in 0 until totalItems) return false
    return abs(to - from) <= ANIMATED_JUMP_LIMIT
}

/** Перекрытие двух соседних экранов при листании кнопкой. */
private val SCROLL_OVERLAP = 24.dp

/** Анимация одного шага. Дольше — похоже на рывок, короче — не видно, что произошло. */
private const val SCROLL_DURATION_MS = 220

/**
 * Сколько постов ещё можно проехать с анимацией при прыжке к краю. На коротком
 * хвосте плавная прокрутка связывает кадры, на длинном — только тормозит.
 */
private const val ANIMATED_JUMP_LIMIT = 8

/** Ниже этой доли экрана шаг не опускается: иначе листание выглядит как «не работает». */
private const val MIN_STEP_RATIO = 0.6f

private val BUTTON_SIZE = 40.dp

/** Погашенная кнопка: видно, что она есть, но нажимать бессмысленно. */
private const val DISABLED_ALPHA = 0.38f