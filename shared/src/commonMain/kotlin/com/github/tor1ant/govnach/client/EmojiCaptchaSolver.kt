package com.github.tor1ant.govnach.client

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** ARGB-пиксели RGBA-картинки, пакетный формат (row-major, [width]*[height]). */
internal data class RgbaImage(val width: Int, val height: Int, val pixels: IntArray)

/** Платформозависимый декодер PNG в ARGB-пиксели; null, если PNG не распарсился. */
internal expect fun decodePng(bytes: ByteArray): RgbaImage?

private data class Bg(val r: Int, val g: Int, val b: Int)

/** Цвет фона — медиана ячеек по краям картинки. */
private fun backgroundColor(image: RgbaImage): Bg {
    val edge = ArrayList<Int>()
    for (x in 0 until image.width) {
        edge += image.pixels[x]
        edge += image.pixels[(image.height - 1) * image.width + x]
    }
    for (y in 0 until image.height) {
        edge += image.pixels[y * image.width]
        edge += image.pixels[y * image.width + image.width - 1]
    }
    var rSum = 0L; var gSum = 0L; var bSum = 0L
    var n = 0
    for (p in edge) {
        val a = (p ushr 24) and 0xff
        if (a > 16) {
            rSum += (p ushr 16) and 0xff
            gSum += (p ushr 8) and 0xff
            bSum += p and 0xff
            n++
        }
    }
    if (n == 0) return Bg(255, 255, 255)
    return Bg((rSum / n).toInt(), (gSum / n).toInt(), (bSum / n).toInt())
}

private fun isContent(p: Int, bg: Bg): Boolean {
    val a = (p ushr 24) and 0xff
    if (a < 16) return false
    val r = (p ushr 16) and 0xff
    val g = (p ushr 8) and 0xff
    val b = p and 0xff
    return maxOf(kotlin.math.abs(r - bg.r), kotlin.math.abs(g - bg.g), kotlin.math.abs(b - bg.b)) > 28
}

private fun contentMask(image: RgbaImage, bg: Bg): BooleanArray {
    val out = BooleanArray(image.width * image.height)
    for (i in out.indices) out[i] = isContent(image.pixels[i], bg)
    return out
}

/** Блокирование всех сегментов с учётом промежутков: столбцы, ненулевые по маске. */
private fun splitImageIntoSegments(image: RgbaImage, bg: Bg): List<Segment> {
    val mask = contentMask(image, bg)
    val segments = ArrayList<Segment>()

    fun columnHasContent(x: Int): Boolean {
        for (y in 0 until image.height) if (mask[y * image.width + x]) return true
        return false
    }

    var x = 0
    while (x < image.width) {
        if (!columnHasContent(x)) { x++; continue }
        val start = x
        while (x < image.width) {
            if (columnHasContent(x)) { x++; continue }
            var gap = 0
            var probe = x
            while (probe < image.width && !columnHasContent(probe)) { gap++; probe++ }
            if (gap >= 6) break
            x = probe
        }
        if (x - start >= 8) segments += Segment(start, x)
    }
    return segments
}

private data class Segment(val startX: Int, val endX: Int)

private fun extract(image: RgbaImage, startX: Int, endX: Int): IntArray {
    val w = endX - startX
    val out = IntArray(w * image.height)
    for (y in 0 until image.height) {
        for (x in startX until endX) {
            out[y * w + (x - startX)] = image.pixels[y * image.width + x]
        }
    }
    return out
}

private const val GRID = 32

/** Блочное усреднение в сетку GRID x GRID, RGB по весу альфа. */
private fun normalizePixels(pixels: IntArray, srcW: Int, srcH: Int): IntArray {
    val out = IntArray(GRID * GRID)
    for (gy in 0 until GRID) {
        for (gx in 0 until GRID) {
            val x0 = (gx * srcW) / GRID
            val x1 = (gx + 1) * srcW / GRID
            val y0 = (gy * srcH) / GRID
            val y1 = (gy + 1) * srcH / GRID
            var rSum = 0.0; var gSum = 0.0; var bSum = 0.0; var aSum = 0.0
            for (y in y0 until y1) {
                for (x in x0 until x1) {
                    val p = pixels[y * srcW + x]
                    val a = (p ushr 24) and 0xff
                    val r = (p ushr 16) and 0xff
                    val g = (p ushr 8) and 0xff
                    val b = p and 0xff
                    rSum += r * a; gSum += g * a; bSum += b * a; aSum += a
                }
            }
            if (aSum <= 0.0) {
                out[gy * GRID + gx] = 0xffffffff.toInt()
            } else {
                val r = (rSum / aSum).toInt().coerceIn(0, 255)
                val g = (gSum / aSum).toInt().coerceIn(0, 255)
                val b = (bSum / aSum).toInt().coerceIn(0, 255)
                out[gy * GRID + gx] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
    return out
}

private fun meanAbsDiff(a: IntArray, b: IntArray): Double {
    var sum = 0.0
    val n = a.size
    for (i in 0 until n) {
        val pa = a[i]
        val pb = b[i]
        val dr = kotlin.math.abs(((pa ushr 16) and 0xff) - ((pb ushr 16) and 0xff))
        val dg = kotlin.math.abs(((pa ushr 8) and 0xff) - ((pb ushr 8) and 0xff))
        val db = kotlin.math.abs((pa and 0xff) - (pb and 0xff))
        sum += dr + dg + db
    }
    return sum / (n * 3.0)
}

/** Обрезка картинки по маске контента (с небольшой границей) + нормализация. */
private fun normalizeIcon(image: RgbaImage): IntArray? {
    val bg = backgroundColor(image)
    val mask = contentMask(image, bg)
    var minX = image.width; var maxX = -1; var minY = image.height; var maxY = -1
    for (y in 0 until image.height) {
        for (x in 0 until image.width) {
            if (mask[y * image.width + x]) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
    }
    if (maxX < 0) return null
    minX = maxOf(0, minX - 2); minY = maxOf(0, minY - 2)
    maxX = minOf(image.width - 1, maxX + 2); maxY = minOf(image.height - 1, maxY + 2)
    val w = maxX - minX + 1
    val h = maxY - minY + 1
    val cropped = IntArray(w * h)
    for (y in minY..maxY) {
        for (x in minX..maxX) {
            cropped[(y - minY) * w + (x - minX)] = image.pixels[y * image.width + x]
        }
    }
    return normalizePixels(cropped, w, h)
}

/**
 * Локальный авторешатель emoji капчи: картинка с очередью emoji сравнивается с клавиатурой
 * попиксельно. Возвращает индексы вариантов с клавиатуры в порядке, в котором их нужно
 * кликнуть слева направо. null — картинка не распарсилась или сегментировать не удалось.
 */
@OptIn(ExperimentalEncodingApi::class)
internal fun solveEmojiCaptchaSequence(
    imageBase64: String?,
    keyboardBase64: List<String>
): List<Int>? {
    if (imageBase64 == null || keyboardBase64.isEmpty()) return null

    val image = decodePng(Base64.decode(imageBase64)) ?: return null
    val bg = backgroundColor(image)
    val segments = splitImageIntoSegments(image, bg)
    if (segments.isEmpty()) return null

    val candidates = keyboardBase64.mapNotNull { b ->
        val pixels = runCatching { decodePng(Base64.decode(b)) }.getOrNull() ?: return@mapNotNull null
        normalizeIcon(pixels)
    }
    if (candidates.size != keyboardBase64.size) return null

    val picks = ArrayList<Int>(segments.size)
    for (segment in segments) {
        val segmentImage = RgbaImage(segment.endX - segment.startX, image.height, extract(image, segment.startX, segment.endX))
        val normalized = normalizeIcon(segmentImage) ?: return null
        var bestIndex = -1
        var bestDist = Double.MAX_VALUE
        for (i in candidates.indices) {
            val d = meanAbsDiff(normalized, candidates[i])
            if (d < bestDist) {
                bestDist = d
                bestIndex = i
            }
        }
        if (bestIndex < 0) return null
        picks += bestIndex
    }
    return picks
}

/** Отладочная сводка: размеры, сегменты и расстояния по кандидату. */
internal fun debugSequence(imageBase64: String?, keyboardBase64: List<String>): String {
    if (imageBase64 == null || keyboardBase64.isEmpty()) return "null"
    val image = decodePng(Base64.decode(imageBase64)) ?: return "decode failed"
    val sb = StringBuilder("image=${image.width}x${image.height}")
    val bg = backgroundColor(image)
    sb.append(" bg=${bg.r},${bg.g},${bg.b}")
    val segments = splitImageIntoSegments(image, bg)
    sb.append(" segments=${segments.size}")
    for (s in segments) sb.append(" [${s.startX}..${s.endX}]")
    val candidates = keyboardBase64.mapNotNull { b ->
        runCatching { decodePng(Base64.decode(b)) }.getOrNull()?.let { normalizeIcon(it) }
    }
    for ((si, segment) in segments.withIndex()) {
        val w = segment.endX - segment.startX
        val extraction = extract(image, segment.startX, segment.endX)
        val normalized = normalizeIcon(RgbaImage(w, image.height, extraction))
        if (normalized == null) { sb.append(" seg$si: normalize failed"); continue }
        sb.append(" seg$si(w=$w):")
        for ((i, cand) in candidates.withIndex()) {
            sb.append(" [$i]=${"%.1f".format(meanAbsDiff(normalized, cand))}")
        }
    }
    return sb.toString()
}
