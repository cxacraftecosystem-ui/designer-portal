package com.offlinetracer.imaging

class Xorshift32(seed: Int) {

    private var state = seed

    fun nextUInt(): Long {
        var s = state
        s = s xor (s shl 13)
        s = s xor (s ushr 17)
        s = s xor (s shl 5)
        state = s
        return s.toLong() and 0xFFFFFFFFL
    }

    fun next(): Double = nextUInt().toDouble() / 4294967296.0
}
