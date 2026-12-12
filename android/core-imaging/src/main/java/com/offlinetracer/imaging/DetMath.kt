package com.offlinetracer.imaging

import kotlin.math.sqrt

object DetMath {

    fun pow(x: Double, y: Double): Double {
        if (y == 0.0) return 1.0
        if (x == 1.0) return 1.0
        if (x.isNaN() || y.isNaN()) return Double.NaN
        if (x == 0.0) return if (y > 0.0) 0.0 else Double.POSITIVE_INFINITY
        if (x < 0.0) return Double.NaN
        return StrictMath.exp(y * StrictMath.log(x))
    }

    fun cbrt(x: Double): Double {
        if (x == 0.0 || x.isNaN() || x.isInfinite()) return x
        val a = if (x < 0.0) -x else x
        var r = StrictMath.exp(StrictMath.log(a) / 3.0)
        r -= (r * r * r - a) / (3.0 * r * r)
        return if (x < 0.0) -r else r
    }

    fun hypot(x: Double, y: Double): Double = sqrt(x * x + y * y)
}
