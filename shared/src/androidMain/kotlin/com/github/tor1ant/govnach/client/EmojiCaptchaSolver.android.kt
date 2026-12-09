package com.github.tor1ant.govnach.client

import android.graphics.BitmapFactory

internal actual fun decodePng(bytes: ByteArray): RgbaImage? {
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
    val w = bmp.width
    val h = bmp.height
    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    bmp.recycle()
    return RgbaImage(w, h, pixels)
}
