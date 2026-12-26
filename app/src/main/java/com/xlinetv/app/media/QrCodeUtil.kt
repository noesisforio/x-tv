package com.xlinetv.app.media

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

object QrCodeUtil {

    fun generate(content: String, sizePx: Int): Bitmap? {
        return try {
            val hints = mapOf(
                EncodeHintType.MARGIN to 1,
                EncodeHintType.CHARACTER_SET to "UTF-8"
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
            val fg = Color.parseColor("#101010")
            val bg = Color.parseColor("#F3F5F7")
            val row = IntArray(sizePx)
            for (y in 0 until sizePx) {
                for (x in 0 until sizePx) {
                    row[x] = if (matrix.get(x, y)) fg else bg
                }
                bmp.setPixels(row, 0, sizePx, 0, y, sizePx, 1)
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }
}
