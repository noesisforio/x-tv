package com.xlinetv.app.data

import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin, zero-WebView implementation of X's `x-client-transaction-id` generator.
 * Derived from public `twitter-site-verification` + `loading-x-anim` SVG cubic-bezier key math.
 */
class XClientTransaction(private val seed: PrefsStore.TxSeed) {

    private val keyBytes: ByteArray = base64Decode(seed.siteVerification)
    private val animationKey: String = computeAnimationKey()

    fun generate(
        method: String,
        path: String,
        timeNowOverride: Int? = null,
        randomByteOverride: Int? = null
    ): String {
        val timeNow = timeNowOverride ?: ((System.currentTimeMillis() / 1000L) - EPOCH_OFFSET).toInt()
        val timeBytes = byteArrayOf(
            (timeNow and 0xFF).toByte(),
            ((timeNow ushr 8) and 0xFF).toByte(),
            ((timeNow ushr 16) and 0xFF).toByte(),
            ((timeNow ushr 24) and 0xFF).toByte()
        )

        val payload = "${method.uppercase()}!$path!$timeNow$DEFAULT_KEYWORD$animationKey"
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))

        val rand = (randomByteOverride ?: SecureRandom().nextInt(256)) and 0xFF
        val raw = ByteArray(keyBytes.size + 4 + 16 + 1)
        var pos = 0
        System.arraycopy(keyBytes, 0, raw, pos, keyBytes.size)
        pos += keyBytes.size
        System.arraycopy(timeBytes, 0, raw, pos, 4)
        pos += 4
        System.arraycopy(digest, 0, raw, pos, 16)
        pos += 16
        raw[pos] = ADDITIONAL_RANDOM_NUMBER.toByte()

        val out = ByteArray(raw.size + 1)
        out[0] = rand.toByte()
        for (i in raw.indices) {
            out[i + 1] = ((raw[i].toInt() and 0xFF) xor rand).toByte()
        }
        return base64EncodeNoPadding(out)
    }

    private fun computeAnimationKey(): String {
        if (keyBytes.size <= seed.rowIndex || seed.animPaths.isEmpty()) return ""
        val rowIndex = (keyBytes[seed.rowIndex].toInt() and 0xFF) % 16
        var frameTime = 1
        for (idx in seed.keyByteIndices) {
            if (idx in keyBytes.indices) {
                frameTime *= ((keyBytes[idx].toInt() and 0xFF) % 16)
            }
        }
        frameTime = (round(frameTime / 10.0) * 10.0).toInt()

        val frameIdx = (keyBytes[5].toInt() and 0xFF) % seed.animPaths.size
        val pathD = seed.animPaths[frameIdx]
        val rows = parsePathRows(pathD)
        if (rows.isEmpty()) return ""
        val frameRow = rows[rowIndex.coerceIn(0, rows.lastIndex)]
        if (frameRow.size < 11) return ""

        val targetTime = frameTime.toDouble() / TOTAL_TIME
        return animate(frameRow, targetTime)
    }

    private fun parsePathRows(d: String): List<List<Int>> {
        val trimmed = if (d.length > 9) d.substring(9) else d
        return trimmed.split('C').mapNotNull { segment ->
            val nums = Regex("-?\\d+").findAll(segment).map { it.value.toInt() }.toList()
            if (nums.isNotEmpty()) nums else null
        }
    }

    private fun animate(frames: List<Int>, targetTime: Double): String {
        val fromColor = doubleArrayOf(frames[0].toDouble(), frames[1].toDouble(), frames[2].toDouble(), 1.0)
        val toColor = doubleArrayOf(frames[3].toDouble(), frames[4].toDouble(), frames[5].toDouble(), 1.0)
        val fromRotation = doubleArrayOf(0.0)
        val toRotation = doubleArrayOf(solve(frames[6].toDouble(), 60.0, 360.0, true))

        val curves = DoubleArray(4) { i ->
            val raw = frames.getOrElse(7 + i) { 0 }.toDouble()
            val minVal = if (i % 2 == 1) -1.0 else 0.0
            solve(raw, minVal, 1.0, false)
        }

        val valT = CubicBezier(curves[0], curves[1], curves[2], curves[3]).value(targetTime)
        val color = interpolate(fromColor, toColor, valT).map { it.coerceIn(0.0, 255.0) }
        val rotation = interpolate(fromRotation, toRotation, valT)
        val matrix = convertRotationToMatrix(rotation[0])

        val sb = StringBuilder()
        for (i in 0..2) {
            sb.append(Integer.toHexString(color[i].roundToInt()))
        }
        for (v in matrix) {
            val rounded = round(v * 100.0) / 100.0
            val absVal = abs(rounded)
            val hexStr = floatToHex(absVal).lowercase()
            val cleaned = when {
                hexStr.startsWith("0.") -> hexStr.substring(1)
                hexStr.isEmpty() -> "0"
                else -> hexStr
            }
            sb.append(cleaned)
        }
        sb.append("00")
        return sb.toString().replace(".", "").replace("-", "")
    }

    private fun solve(value: Double, minVal: Double, maxVal: Double, rounding: Boolean): Double {
        val result = value * (maxVal - minVal) / 255.0 + minVal
        return if (rounding) floor(result) else round(result * 100.0) / 100.0
    }

    private fun interpolate(from: DoubleArray, to: DoubleArray, f: Double): DoubleArray =
        DoubleArray(from.size) { i -> from[i] * (1.0 - f) + to[i] * f }

    private fun convertRotationToMatrix(degrees: Double): DoubleArray {
        val rad = Math.toRadians(degrees)
        val c = cos(rad)
        val s = sin(rad)
        return doubleArrayOf(c, -s, s, c)
    }

    internal class CubicBezier(
        private val x1: Double,
        private val y1: Double,
        private val x2: Double,
        private val y2: Double
    ) {
        fun value(time: Double): Double {
            if (time <= 0.0) {
                val slope = when {
                    x1 > 0.0 -> y1 / x1
                    y1 == 0.0 && x2 > 0.0 -> y2 / x2
                    else -> 0.0
                }
                return slope * time
            }
            if (time >= 1.0) {
                val slope = when {
                    x2 < 1.0 -> (y2 - 1.0) / (x2 - 1.0)
                    x2 == 1.0 && x1 < 1.0 -> (y1 - 1.0) / (x1 - 1.0)
                    else -> 0.0
                }
                return 1.0 + slope * (time - 1.0)
            }
            var start = 0.0
            var end = 1.0
            var mid = 0.5
            while (start < end) {
                mid = (start + end) / 2.0
                val xEst = calc(x1, x2, mid)
                if (abs(time - xEst) < 1e-5) return calc(y1, y2, mid)
                if (xEst < time) start = mid else end = mid
            }
            return calc(y1, y2, mid)
        }

        private fun calc(a: Double, b: Double, m: Double): Double =
            3.0 * a * (1.0 - m) * (1.0 - m) * m + 3.0 * b * (1.0 - m) * m * m + m * m * m
    }

    companion object {
        private const val EPOCH_OFFSET = 1682924400L
        private const val TOTAL_TIME = 4096.0
        private const val DEFAULT_KEYWORD = "obfiowerehiring"
        private const val ADDITIONAL_RANDOM_NUMBER = 3

        private const val B64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        internal fun floatToHex(x: Double): String {
            var quotient = floor(x).toLong()
            var fraction = x - quotient
            val intPart = StringBuilder()
            if (quotient == 0L) {
                intPart.append('0')
            } else {
                while (quotient > 0L) {
                    val rem = (quotient % 16L).toInt()
                    intPart.insert(0, if (rem > 9) ('A' + (rem - 10)) else ('0' + rem))
                    quotient /= 16L
                }
            }
            if (fraction <= 1e-9) return intPart.toString()
            val fracPart = StringBuilder(".")
            var guard = 0
            while (fraction > 1e-9 && guard < 12) {
                fraction *= 16.0
                val digit = floor(fraction).toInt()
                fraction -= digit
                fracPart.append(if (digit > 9) ('A' + (digit - 10)) else ('0' + digit))
                guard++
            }
            return intPart.append(fracPart).toString()
        }

        internal fun base64EncodeNoPadding(input: ByteArray): String {
            val out = StringBuilder((input.size * 4 + 2) / 3)
            var i = 0
            while (i < input.size) {
                val b0 = input[i++].toInt() and 0xFF
                val has1 = i < input.size
                val b1 = if (has1) input[i++].toInt() and 0xFF else 0
                val has2 = i < input.size
                val b2 = if (has2) input[i++].toInt() and 0xFF else 0

                out.append(B64_ALPHABET[(b0 ushr 2) and 0x3F])
                out.append(B64_ALPHABET[((b0 and 0x03) shl 4) or ((b1 ushr 4) and 0x0F)])
                if (has1) {
                    out.append(B64_ALPHABET[((b1 and 0x0F) shl 2) or ((b2 ushr 6) and 0x03)])
                }
                if (has2) {
                    out.append(B64_ALPHABET[b2 and 0x3F])
                }
            }
            return out.toString()
        }

        internal fun base64Decode(str: String): ByteArray {
            val clean = str.trim().replace("=", "")
            val out = ByteArray((clean.length * 3) / 4)
            var outIdx = 0
            var buffer = 0
            var bits = 0
            for (ch in clean) {
                val v = B64_ALPHABET.indexOf(ch)
                if (v < 0) continue
                buffer = (buffer shl 6) or v
                bits += 6
                if (bits >= 8) {
                    bits -= 8
                    if (outIdx < out.size) {
                        out[outIdx++] = ((buffer ushr bits) and 0xFF).toByte()
                    }
                }
            }
            return if (outIdx == out.size) out else out.copyOf(outIdx)
        }
    }
}
