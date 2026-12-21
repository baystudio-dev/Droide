package com.baystudio.droide.core

/** QR Model 2, version 3-L, byte mode, one RS block, mask 0. Only short ASCII LAN URLs.
 * No bitmap cache, network request, permissions or general barcode library. */
internal object LanQr {
    const val SIZE = 29
    const val MARGIN = 4

    fun encode(url: String): BooleanArray {
        require(url.length <= 53 && url.all { it.code in 33..126 })
        val words = IntArray(70)
        var position = 0
        fun put(value: Int, length: Int) {
            for (bit in length - 1 downTo 0) {
                val i = position++
                words[i / 8] = words[i / 8] or (((value ushr bit) and 1) shl (7 - i % 8))
            }
        }
        put(4, 4)
        put(url.length, 8)
        url.forEach { put(it.code, 8) }
        put(0, 4)
        while (position < 55 * 8) put(if (position / 8 % 2 == url.length % 2) 236 else 17, 8)
        parity(words)

        val matrix = BooleanArray(SIZE * SIZE)
        val fixed = BooleanArray(matrix.size)
        fun set(x: Int, y: Int, value: Boolean) {
            if (x !in 0 until SIZE || y !in 0 until SIZE) return
            fixed[y * SIZE + x] = true
            matrix[y * SIZE + x] = value
        }
        for (i in 0 until SIZE) {
            set(i, 6, i % 2 == 0)
            set(6, i, i % 2 == 0)
        }
        for (dy in -4..4) for (dx in -4..4) {
            val distance = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
            val dark = distance <= 1 || distance == 3
            set(3 + dx, 3 + dy, dark)
            set(25 + dx, 3 + dy, dark)
            set(3 + dx, 25 + dy, dark)
            if (distance <= 2) set(22 + dx, 22 + dy, distance != 1)
        }
        for (i in 0..14) {
            val bit = (0x77c4 ushr i) and 1 != 0 // L, mask 0, including format parity and XOR
            when (i) {
                in 0..5 -> set(8, i, bit)
                in 6..7 -> set(8, i + 1, bit)
                8 -> set(7, 8, bit)
                else -> set(14 - i, 8, bit)
            }
            if (i < 8) set(SIZE - 1 - i, 8, bit) else set(8, SIZE - 15 + i, bit)
        }
        set(8, SIZE - 8, true)

        position = 0
        var right = SIZE - 1
        var up = true
        while (right > 0) {
            if (right == 6) right--
            for (i in 0 until SIZE) {
                val y = if (up) SIZE - 1 - i else i
                for (x in right downTo right - 1) {
                    val index = y * SIZE + x
                    if (fixed[index]) continue
                    val data = position < 560 && (words[position / 8] ushr (7 - position % 8)) and 1 != 0
                    matrix[index] = data xor ((x + y) % 2 == 0)
                    position++
                }
            }
            up = !up
            right -= 2
        }
        check(position == 567)
        return matrix
    }

    private fun parity(words: IntArray) {
        fun multiply(a: Int, b: Int): Int {
            var v = 0
            for (i in 7 downTo 0) {
                v = (v shl 1) xor (if (v and 128 != 0) 0x11d else 0)
                if ((b ushr i) and 1 != 0) v = v xor a
            }
            return v
        }
        val generator = IntArray(16)
        generator[0] = 1
        var root = 1
        for (i in 1..15) {
            for (j in i downTo 1) generator[j] = generator[j] xor multiply(generator[j - 1], root)
            root = multiply(root, 2)
        }
        val remainder = words.copyOf()
        for (i in 0 until 55) {
            for (j in 1..15) remainder[i+j] = remainder[i+j] xor multiply(generator[j], remainder[i])
        }
        remainder.copyInto(words, destinationOffset = 55, startIndex = 55)
    }
}
