package dev.vis.ark.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pure-Kotlin ISO/IEC 18004 QR Code matrix generator (Byte Mode, ECC Level M, Versions 1–7).
 * Requires zero external dependencies and is directly JVM-unit-testable.
 */
object QrCodeEncoder {
    data class Matrix(val size: Int, val modules: BooleanArray) {
        fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    private data class Spec(
        val version: Int,
        val totalDataCodewords: Int,
        val ecPerBlock: Int,
        val numBlocks: Int,
        val dataPerBlock: Int,
        val remainderBits: Int,
        val alignCenters: IntArray,
    )

    // Level M specs (ECC bits = 00) for Versions 1..7 (max 122 UTF-8 bytes)
    private val SPECS = listOf(
        Spec(1, 16, 10, 1, 16, 0, intArrayOf()),
        Spec(2, 28, 16, 1, 28, 7, intArrayOf(6, 18)),
        Spec(3, 44, 26, 1, 44, 7, intArrayOf(6, 22)),
        Spec(4, 64, 18, 2, 32, 7, intArrayOf(6, 26)),
        Spec(5, 86, 24, 2, 43, 7, intArrayOf(6, 30)),
        Spec(6, 108, 16, 4, 27, 7, intArrayOf(6, 34)),
        Spec(7, 124, 18, 4, 31, 0, intArrayOf(6, 22, 38)),
    )

    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_LOG[x] = i
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) GF_EXP[i] = GF_EXP[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else GF_EXP[GF_LOG[a] + GF_LOG[b]]

    private fun rsDivisor(degree: Int): IntArray {
        var res = IntArray(degree)
        res[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                res[j] = gfMul(res[j], root)
                if (j + 1 < degree) res[j] = res[j] xor res[j + 1]
            }
            root = gfMul(root, 0x02)
        }
        return res
    }

    private fun rsRemainder(data: ByteArray, degree: Int): ByteArray {
        val gen = rsDivisor(degree)
        val res = IntArray(degree)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor res[0]
            System.arraycopy(res, 1, res, 0, degree - 1)
            res[degree - 1] = 0
            for (j in 0 until degree) {
                res[j] = res[j] xor gfMul(gen[j], factor)
            }
        }
        return ByteArray(degree) { res[it].toByte() }
    }

    fun encode(text: String): Matrix {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { bytes.size + 2 <= it.totalDataCodewords }
            ?: error("QR payload exceeds 122 bytes")
        val size = 17 + 4 * spec.version

        // 1. Build data bits (Byte mode 0100, 8-bit length)
        val bits = ArrayList<Boolean>(spec.totalDataCodewords * 8)
        fun appendBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits += ((value ushr i) and 1) != 0
        }
        appendBits(0b0100, 4)
        appendBits(bytes.size, 8)
        bytes.forEach { appendBits(it.toInt() and 0xFF, 8) }

        val maxBits = spec.totalDataCodewords * 8
        val term = minOf(4, maxBits - bits.size)
        repeat(term) { bits += false }
        while (bits.size % 8 != 0) bits += false
        var padByte = 0xEC
        while (bits.size < maxBits) {
            appendBits(padByte, 8)
            padByte = if (padByte == 0xEC) 0x11 else 0xEC
        }

        val dataCodewords = ByteArray(spec.totalDataCodewords) { idx ->
            var v = 0
            for (b in 0 until 8) {
                if (bits[idx * 8 + b]) v = v or (1 shl (7 - b))
            }
            v.toByte()
        }

        // 2. Split into RS blocks & interleave
        val dataBlocks = Array(spec.numBlocks) { b ->
            val start = b * spec.dataPerBlock
            dataCodewords.copyOfRange(start, start + spec.dataPerBlock)
        }
        val ecBlocks = Array(spec.numBlocks) { b -> rsRemainder(dataBlocks[b], spec.ecPerBlock) }
        val allCodewords = ArrayList<Byte>(spec.totalDataCodewords + spec.numBlocks * spec.ecPerBlock)
        for (i in 0 until spec.dataPerBlock) {
            for (b in 0 until spec.numBlocks) allCodewords += dataBlocks[b][i]
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.numBlocks) allCodewords += ecBlocks[b][i]
        }

        val totalBits = ArrayList<Boolean>(allCodewords.size * 8 + spec.remainderBits)
        allCodewords.forEach { cw ->
            val v = cw.toInt() and 0xFF
            for (b in 7 downTo 0) totalBits += ((v ushr b) and 1) != 0
        }
        repeat(spec.remainderBits) { totalBits += false }

        // 3. Function patterns
        val grid = BooleanArray(size * size)
        val isFunc = BooleanArray(size * size)
        fun setFunc(x: Int, y: Int, black: Boolean) {
            grid[y * size + x] = black
            isFunc[y * size + x] = true
        }

        fun drawFinder(ox: Int, oy: Int) {
            for (dy in -1..7) for (dx in -1..7) {
                val x = ox + dx
                val y = oy + dy
                if (x !in 0 until size || y !in 0 until size) continue
                val dist = maxOf(kotlin.math.abs(dx - 3), kotlin.math.abs(dy - 3))
                setFunc(x, y, dist != 2 && dist != 4)
            }
        }
        drawFinder(0, 0)
        drawFinder(size - 7, 0)
        drawFinder(0, size - 7)

        for (i in 8 until size - 8) {
            val b = i % 2 == 0
            setFunc(i, 6, b)
            setFunc(6, i, b)
        }
        setFunc(8, size - 8, true) // Dark module

        for (cy in spec.alignCenters) for (cx in spec.alignCenters) {
            if ((cx < 9 && cy < 9) || (cx > size - 10 && cy < 9) || (cx < 9 && cy > size - 10)) continue
            for (dy in -2..2) for (dx in -2..2) {
                setFunc(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
            }
        }

        // Reserve format info bits & version 7 version info bits
        for (i in 0..8) {
            if (!isFunc[i * size + 8]) isFunc[i * size + 8] = true
            if (!isFunc[8 * size + i]) isFunc[8 * size + i] = true
        }
        for (i in 0..7) {
            isFunc[8 * size + (size - 1 - i)] = true
            isFunc[(size - 1 - i) * size + 8] = true
        }
        if (spec.version >= 7) {
            var rem = spec.version
            for (i in 0 until 12) rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25)
            val bitsVer = (spec.version shl 12) or rem
            for (i in 0 until 18) {
                val bit = ((bitsVer ushr i) and 1) != 0
                val a = size - 11 + i % 3
                val b = i / 3
                setFunc(a, b, bit)
                setFunc(b, a, bit)
            }
        }

        // 4. Zig-zag data placement
        var bitIdx = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5
            for (vert in 0 until size) {
                for (j in 0 until 2) {
                    val x = right - j
                    val upward = ((right + 1) and 2) == 0
                    val y = if (upward) size - 1 - vert else vert
                    if (!isFunc[y * size + x] && bitIdx < totalBits.size) {
                        grid[y * size + x] = totalBits[bitIdx++]
                    }
                }
            }
            right -= 2
        }

        // 5. Evaluate masks 0..7 & pick lowest penalty
        fun applyMask(mask: Int, buf: BooleanArray) {
            for (y in 0 until size) for (x in 0 until size) {
                if (isFunc[y * size + x]) continue
                val invert = when (mask) {
                    0 -> (x + y) % 2 == 0
                    1 -> y % 2 == 0
                    2 -> x % 3 == 0
                    3 -> (x + y) % 3 == 0
                    4 -> (x / 3 + y / 2) % 2 == 0
                    5 -> (x * y) % 2 + (x * y) % 3 == 0
                    6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
                    else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
                }
                if (invert) buf[y * size + x] = !buf[y * size + x]
            }
            // Write format bits for ECC level M (0 = 0b00)
            val data = (0b00 shl 3) or mask
            var rem = data
            for (i in 0 until 10) rem = (rem shl 1) xor ((rem ushr 9) * 0x537)
            val fmt = ((data shl 10) or rem) xor 0x5412
            fun fmtBit(b: Int) = ((fmt ushr b) and 1) != 0
            // Copy 1 (around top-left finder)
            for (i in 0..5) buf[8 * size + i] = fmtBit(14 - i)
            buf[8 * size + 7] = fmtBit(8)
            buf[8 * size + 8] = fmtBit(7)
            buf[7 * size + 8] = fmtBit(6)
            for (i in 0..5) buf[(5 - i) * size + 8] = fmtBit(5 - i)
            // Copy 2 (bottom-left vertical + top-right horizontal)
            for (i in 0..6) buf[(size - 1 - i) * size + 8] = fmtBit(14 - i)
            for (i in 0..7) buf[8 * size + (size - 8 + i)] = fmtBit(7 - i)
            buf[(size - 8) * size + 8] = true
        }

        var bestScore = Int.MAX_VALUE
        var bestGrid = grid.copyOf()
        for (m in 0..7) {
            val candidate = grid.copyOf()
            applyMask(m, candidate)
            val score = penaltyScore(size, candidate)
            if (score < bestScore) {
                bestScore = score
                bestGrid = candidate
            }
        }
        return Matrix(size, bestGrid)
    }

    private fun penaltyScore(size: Int, m: BooleanArray): Int {
        var score = 0
        // Horizontal & vertical runs
        for (y in 0 until size) {
            var runColor = m[y * size]
            var runLen = 1
            for (x in 1 until size) {
                val c = m[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        for (x in 0 until size) {
            var runColor = m[x]
            var runLen = 1
            for (y in 1 until size) {
                val c = m[y * size + x]
                if (c == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) score += 3 + (runLen - 5)
                    runColor = c
                    runLen = 1
                }
            }
            if (runLen >= 5) score += 3 + (runLen - 5)
        }
        // 2x2 blocks
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = m[y * size + x]
            if (c == m[y * size + x + 1] && c == m[(y + 1) * size + x] && c == m[(y + 1) * size + x + 1]) {
                score += 3
            }
        }
        return score
    }
}

@Composable
fun QrCodeCanvas(
    payload: String,
    contentDescriptionText: String,
    modifier: Modifier = Modifier,
    size: Dp = 200.dp,
) {
    val matrix = remember(payload) { runCatching { QrCodeEncoder.encode(payload) }.getOrNull() }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .padding(14.dp)
            .semantics { contentDescription = contentDescriptionText },
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.size(size - 28.dp)) {
                val cell = this.size.width / matrix.size
                val r = cell * 0.24f
                for (y in 0 until matrix.size) {
                    for (x in 0 until matrix.size) {
                        if (matrix.get(x, y)) {
                            drawRoundRect(
                                color = Color(0xFF111318),
                                topLeft = Offset(x * cell, y * cell),
                                size = Size(cell + 0.5f, cell + 0.5f),
                                cornerRadius = CornerRadius(r, r),
                            )
                        }
                    }
                }
            }
        }
    }
}
