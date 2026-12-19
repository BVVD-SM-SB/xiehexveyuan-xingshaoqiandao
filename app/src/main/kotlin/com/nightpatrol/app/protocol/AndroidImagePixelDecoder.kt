package com.nightpatrol.app.protocol

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.nightpatrol.protocol.cas.ImagePixelDecoder
import com.nightpatrol.protocol.cas.SliderImagePixels

class AndroidImagePixelDecoder : ImagePixelDecoder {
    override fun decode(bytes: ByteArray): SliderImagePixels? {
        if (bytes.isEmpty()) return null
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
            inMutable = false
        }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        return try {
            if (bmp.config == Bitmap.Config.HARDWARE || bmp.width <= 0 || bmp.height <= 0) {
                return null
            }
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            SliderImagePixels(bmp.width, bmp.height, pixels)
        } finally {
            bmp.recycle()
        }
    }
}
