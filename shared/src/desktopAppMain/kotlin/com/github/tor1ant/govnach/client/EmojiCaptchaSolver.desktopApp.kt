package com.github.tor1ant.govnach.client

import javax.imageio.ImageIO

internal actual fun decodePng(bytes: ByteArray): RgbaImage? = runCatching {
    val buffered = ImageIO.read(bytes.inputStream()) ?: return null
    val w = buffered.width
    val h = buffered.height
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        for (x in 0 until w) {
            pixels[y * w + x] = buffered.getRGB(x, y)
        }
    }
    RgbaImage(w, h, pixels)
}.getOrNull()
