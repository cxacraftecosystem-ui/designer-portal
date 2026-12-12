package com.offlinetracer.vector

import com.offlinetracer.imaging.Flatten
import com.offlinetracer.imaging.Mask
import com.offlinetracer.imaging.NoiseSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.imaging.Xorshift32
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import com.offlinetracer.imaging.DetMath

object ColourRegions {

    data class FitParams(
        val colours: Int,
        val simplify: Float,
        val fitError: Float,
        val corner: Float,
        val smoothIterations: Int,
    )

    class Edge(
        val start: Int,
        val end: Int,
        val left: Int,
        val right: Int,
        val closed: Boolean,
        val firstDir: Int,
        val lastDir: Int,
        val corners: IntArray,
        val area2: Long,
        val path: VecPath,
    )

    data class EdgeRef(val edge: Int, val reversed: Boolean)

    class Region(
        val id: Int,
        val label: Int,
        val area: Int,
        val enclosed: Double,
        val rings: List<List<EdgeRef>>,
    )

    class Result(
        val width: Int,
        val height: Int,
        val paletteLab: DoubleArray,
        val palette: List<Int>,
        val automatic: Boolean,
        val labels: ByteArray,
        val regionOf: IntArray,
        val vertices: IntArray,
        val edges: List<Edge>,
        val regions: List<Region>,
        val order: IntArray,
        val shapes: List<VecShape>,
        val minRegionArea: Int,
        val merged: Int,
        val coloursUsed: Int,
    )

    class Components(val id: IntArray, val count: Int, val area: IntArray, val label: ByteArray)

    private const val COLLINEAR_TOLERANCE = 0.05f
    private const val POW25_7 = 6103515625.0
    private const val DEG = 180.0 / PI
    private const val RAD = PI / 180.0
    private const val XN = 0.95047
    private const val YN = 1.0
    private const val ZN = 1.08883
    private const val LAB_DELTA = 6.0 / 29.0
    private const val LAB_T0 = LAB_DELTA * LAB_DELTA * LAB_DELTA
    private const val LAB_M = 1.0 / (3.0 * LAB_DELTA * LAB_DELTA)
    private const val LAB_OFFSET = 4.0 / 29.0
    private val DX = intArrayOf(1, 0, -1, 0)
    private val DY = intArrayOf(0, 1, 0, -1)

    private val LINEAR: DoubleArray = DoubleArray(256) { i ->
        val c = i / 255.0
        snap(if (c <= 0.04045) c / 12.92 else DetMath.pow((c + 0.055) / 1.055, 2.4))
    }

    fun snap(v: Double): Double = floor(v * ColourSpec.SNAP_SCALE + 0.5) / ColourSpec.SNAP_SCALE

    private fun labF(t: Double): Double = if (t > LAB_T0) DetMath.cbrt(t) else LAB_M * t + LAB_OFFSET

    private fun labFInverse(f: Double): Double = if (f > LAB_DELTA) f * f * f else (f - LAB_OFFSET) / LAB_M

    fun labOf(argb: Int, out: DoubleArray, o: Int) {
        val rl = LINEAR[(argb ushr 16) and 0xFF]
        val gl = LINEAR[(argb ushr 8) and 0xFF]
        val bl = LINEAR[argb and 0xFF]
        val x = 0.4124564 * rl + 0.3575761 * gl + 0.1804375 * bl
        val y = 0.2126729 * rl + 0.7151522 * gl + 0.072175 * bl
        val z = 0.0193339 * rl + 0.119192 * gl + 0.9503041 * bl
        val fx = labF(x / XN)
        val fy = labF(y / YN)
        val fz = labF(z / ZN)
        out[o] = snap(116.0 * fy - 16.0)
        out[o + 1] = snap(500.0 * (fx - fy))
        out[o + 2] = snap(200.0 * (fy - fz))
    }

    private fun channelByte(l: Double): Int {
        val c = if (l <= 0.0) 0.0 else if (l >= 1.0) 1.0 else if (l <= 0.0031308) 12.92 * l else 1.055 * DetMath.pow(l, 1.0 / 2.4) - 0.055
        val v = floor(c * 255.0 + 0.5).toInt()
        return if (v < 0) 0 else if (v > 255) 255 else v
    }

    fun argbOfLab(l: Double, a: Double, b: Double): Int {
        val fy = (l + 16.0) / 116.0
        val fx = fy + a / 500.0
        val fz = fy - b / 200.0
        val x = XN * labFInverse(fx)
        val y = YN * labFInverse(fy)
        val z = ZN * labFInverse(fz)
        val rl = 3.2404542 * x - 1.5371385 * y - 0.4985314 * z
        val gl = -0.969266 * x + 1.8760108 * y + 0.041556 * z
        val bl = 0.0556434 * x - 0.2040259 * y + 1.0572252 * z
        return (0xFF shl 24) or (channelByte(rl) shl 16) or (channelByte(gl) shl 8) or channelByte(bl)
    }

    private fun pow7(v: Double): Double {
        val v2 = v * v
        val v3 = v2 * v
        return v3 * v3 * v
    }

    private fun hueDegrees(b: Double, a: Double): Double {
        if (b == 0.0 && a == 0.0) return 0.0
        val h = StrictMath.atan2(b, a) * DEG
        return if (h < 0.0) h + 360.0 else h
    }

    fun deltaE00(l1: Double, a1: Double, b1: Double, l2: Double, a2: Double, b2: Double): Double {
        val c1 = sqrt(a1 * a1 + b1 * b1)
        val c2 = sqrt(a2 * a2 + b2 * b2)
        val cBar7 = pow7((c1 + c2) / 2.0)
        val g = 0.5 * (1.0 - sqrt(cBar7 / (cBar7 + POW25_7)))
        val a1p = (1.0 + g) * a1
        val a2p = (1.0 + g) * a2
        val c1p = sqrt(a1p * a1p + b1 * b1)
        val c2p = sqrt(a2p * a2p + b2 * b2)
        val h1p = hueDegrees(b1, a1p)
        val h2p = hueDegrees(b2, a2p)
        val dLp = l2 - l1
        val dCp = c2p - c1p
        val chroma = c1p * c2p
        var dhp = 0.0
        if (chroma != 0.0) {
            dhp = h2p - h1p
            if (dhp > 180.0) dhp -= 360.0 else if (dhp < -180.0) dhp += 360.0
        }
        val dHp = 2.0 * sqrt(chroma) * StrictMath.sin((dhp / 2.0) * RAD)
        val lBar = (l1 + l2) / 2.0
        val cBarP = (c1p + c2p) / 2.0
        val hBar = when {
            chroma == 0.0 -> h1p + h2p
            abs(h1p - h2p) <= 180.0 -> (h1p + h2p) / 2.0
            h1p + h2p < 360.0 -> (h1p + h2p + 360.0) / 2.0
            else -> (h1p + h2p - 360.0) / 2.0
        }
        val t = 1.0 -
            0.17 * StrictMath.cos((hBar - 30.0) * RAD) +
            0.24 * StrictMath.cos(2.0 * hBar * RAD) +
            0.32 * StrictMath.cos((3.0 * hBar + 6.0) * RAD) -
            0.2 * StrictMath.cos((4.0 * hBar - 63.0) * RAD)
        val q = (hBar - 275.0) / 25.0
        val dTheta = 30.0 * StrictMath.exp(-(q * q))
        val cBarP7 = pow7(cBarP)
        val rc = 2.0 * sqrt(cBarP7 / (cBarP7 + POW25_7))
        val lm = (lBar - 50.0) * (lBar - 50.0)
        val sl = 1.0 + (0.015 * lm) / sqrt(20.0 + lm)
        val sc = 1.0 + 0.045 * cBarP
        val sh = 1.0 + 0.015 * cBarP * t
        val rt = -StrictMath.sin(2.0 * dTheta * RAD) * rc
        val tl = dLp / sl
        val tc = dCp / sc
        val th = dHp / sh
        val sum = tl * tl + tc * tc + th * th + rt * tc * th
        return snap(sqrt(if (sum > 0.0) sum else 0.0))
    }

    fun toLab(src: RgbaImage): DoubleArray {
        val n = src.width * src.height
        val out = DoubleArray(3 * n)
        for (i in 0 until n) labOf(src.pixels[i], out, 3 * i)
        return out
    }

    fun bilateral(lab: DoubleArray, w: Int, h: Int): DoubleArray {
        val r = ColourSpec.BILATERAL_RADIUS
        val ss = ColourSpec.BILATERAL_SIGMA_SPACE
        val sr = ColourSpec.BILATERAL_SIGMA_RANGE
        val side = 2 * r + 1
        val spatial = DoubleArray(side * side)
        for (dy in -r..r) {
            for (dx in -r..r) {
                spatial[(dy + r) * side + dx + r] = snap(StrictMath.exp(-(dx * dx + dy * dy).toDouble() / (2.0 * ss * ss)))
            }
        }
        val scale = ColourSpec.RANGE_TABLE_SCALE
        val cutoff = ColourSpec.RANGE_CUTOFF_SIGMAS * sr
        val cutoff2 = cutoff * cutoff
        val size = ceil(cutoff2 * scale).toInt()
        val range = DoubleArray(size) { i -> snap(StrictMath.exp(-((i + 0.5) / scale) / (2.0 * sr * sr))) }
        val out = DoubleArray(lab.size)
        for (y in 0 until h) {
            val y0 = if (y - r < 0) 0 else y - r
            val y1 = if (y + r > h - 1) h - 1 else y + r
            for (x in 0 until w) {
                val x0 = if (x - r < 0) 0 else x - r
                val x1 = if (x + r > w - 1) w - 1 else x + r
                val p = 3 * (y * w + x)
                val lp = lab[p]
                val ap = lab[p + 1]
                val bp = lab[p + 2]
                var sw = 0.0
                var sl = 0.0
                var sa = 0.0
                var sb = 0.0
                for (yy in y0..y1) {
                    val krow = (yy - y + r) * side - x + r
                    for (xx in x0..x1) {
                        val q = 3 * (yy * w + xx)
                        val dl = lab[q] - lp
                        val da = lab[q + 1] - ap
                        val db = lab[q + 2] - bp
                        val d2 = dl * dl + da * da + db * db
                        if (d2 >= cutoff2) continue
                        val wt = spatial[krow + xx] * range[floor(d2 * scale).toInt()]
                        sw += wt
                        sl += wt * lab[q]
                        sa += wt * lab[q + 1]
                        sb += wt * lab[q + 2]
                    }
                }
                out[p] = sl / sw
                out[p + 1] = sa / sw
                out[p + 2] = sb / sw
            }
        }
        return out
    }

    private fun nearest(lab: DoubleArray, p: Int, cents: DoubleArray, k: Int): Int {
        var best = 0
        var bestD = Double.POSITIVE_INFINITY
        for (c in 0 until k) {
            val dl = lab[p] - cents[3 * c]
            val da = lab[p + 1] - cents[3 * c + 1]
            val db = lab[p + 2] - cents[3 * c + 2]
            val d = dl * dl + da * da + db * db
            if (d < bestD) {
                bestD = d
                best = c
            }
        }
        return best
    }

    private fun seedCentroids(samples: DoubleArray, count: Int, k: Int, cents: DoubleArray): Int {
        val rng = Xorshift32(ColourSpec.SEED.toInt())
        val first = floor(rng.next() * count).toInt()
        cents[0] = samples[3 * first]
        cents[1] = samples[3 * first + 1]
        cents[2] = samples[3 * first + 2]
        val d2 = DoubleArray(count)
        for (s in 0 until count) {
            val dl = samples[3 * s] - cents[0]
            val da = samples[3 * s + 1] - cents[1]
            val db = samples[3 * s + 2] - cents[2]
            d2[s] = dl * dl + da * da + db * db
        }
        var chosen = 1
        while (chosen < k) {
            var total = 0.0
            for (s in 0 until count) total += d2[s]
            if (!(total > 0.0)) break
            val target = rng.next() * total
            var acc = 0.0
            var pick = -1
            for (s in 0 until count) {
                acc += d2[s]
                if (acc > target && d2[s] > 0.0) {
                    pick = s
                    break
                }
            }
            if (pick < 0) {
                for (s in count - 1 downTo 0) {
                    if (d2[s] > 0.0) {
                        pick = s
                        break
                    }
                }
            }
            val c = chosen
            cents[3 * c] = samples[3 * pick]
            cents[3 * c + 1] = samples[3 * pick + 1]
            cents[3 * c + 2] = samples[3 * pick + 2]
            chosen++
            for (s in 0 until count) {
                val dl = samples[3 * s] - cents[3 * c]
                val da = samples[3 * s + 1] - cents[3 * c + 1]
                val db = samples[3 * s + 2] - cents[3 * c + 2]
                val d = dl * dl + da * da + db * db
                if (d < d2[s]) d2[s] = d
            }
        }
        return chosen
    }

    private fun lloyd(samples: DoubleArray, count: Int, cents: DoubleArray, k: Int) {
        for (iter in 0 until ColourSpec.MAX_ITERATIONS) {
            val sums = DoubleArray(3 * k)
            val counts = IntArray(k)
            for (s in 0 until count) {
                val c = nearest(samples, 3 * s, cents, k)
                sums[3 * c] += samples[3 * s]
                sums[3 * c + 1] += samples[3 * s + 1]
                sums[3 * c + 2] += samples[3 * s + 2]
                counts[c]++
            }
            var maxMove = 0.0
            for (c in 0 until k) {
                if (counts[c] == 0) continue
                val nl = sums[3 * c] / counts[c]
                val na = sums[3 * c + 1] / counts[c]
                val nb = sums[3 * c + 2] / counts[c]
                val dl = nl - cents[3 * c]
                val da = na - cents[3 * c + 1]
                val db = nb - cents[3 * c + 2]
                val move = sqrt(dl * dl + da * da + db * db)
                if (move > maxMove) maxMove = move
                cents[3 * c] = nl
                cents[3 * c + 1] = na
                cents[3 * c + 2] = nb
            }
            if (maxMove <= ColourSpec.MOVE_BELOW) break
        }
    }

    private fun memberCounts(samples: DoubleArray, count: Int, cents: DoubleArray, k: Int): DoubleArray {
        val counts = DoubleArray(k)
        for (s in 0 until count) counts[nearest(samples, 3 * s, cents, k)] += 1.0
        return counts
    }

    private fun mergeAlike(cents: DoubleArray, weights: DoubleArray, k: Int): Int {
        var n = k
        while (n > 1) {
            var bi = -1
            var bj = -1
            var bestD = Double.POSITIVE_INFINITY
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val d = deltaE00(cents[3 * i], cents[3 * i + 1], cents[3 * i + 2], cents[3 * j], cents[3 * j + 1], cents[3 * j + 2])
                    if (d < bestD) {
                        bestD = d
                        bi = i
                        bj = j
                    }
                }
            }
            if (!(bestD < ColourSpec.MERGE_BELOW)) break
            val wi = weights[bi]
            val wj = weights[bj]
            val total = wi + wj
            for (ch in 0 until 3) {
                cents[3 * bi + ch] = if (total > 0.0) {
                    (cents[3 * bi + ch] * wi + cents[3 * bj + ch] * wj) / total
                } else {
                    (cents[3 * bi + ch] + cents[3 * bj + ch]) / 2.0
                }
            }
            weights[bi] = total
            for (j in bj until n - 1) {
                cents[3 * j] = cents[3 * j + 3]
                cents[3 * j + 1] = cents[3 * j + 4]
                cents[3 * j + 2] = cents[3 * j + 5]
                weights[j] = weights[j + 1]
            }
            n--
        }
        return n
    }

    fun palette(lab: DoubleArray, n: Int, requested: Int): Pair<DoubleArray, Int> {
        val stride = ColourSpec.SAMPLE_STRIDE
        val samplesCount = (n + stride - 1) / stride
        val samples = DoubleArray(3 * samplesCount)
        for (s in 0 until samplesCount) {
            val p = 3 * s * stride
            samples[3 * s] = lab[p]
            samples[3 * s + 1] = lab[p + 1]
            samples[3 * s + 2] = lab[p + 2]
        }
        val cents = DoubleArray(3 * 16)
        var k = seedCentroids(samples, samplesCount, if (requested > 0) requested else ColourSpec.AUTO_START_K, cents)
        lloyd(samples, samplesCount, cents, k)
        if (requested == 0) {
            val merged = mergeAlike(cents, memberCounts(samples, samplesCount, cents, k), k)
            if (merged != k) {
                k = merged
                lloyd(samples, samplesCount, cents, k)
            }
        }
        return Pair(cents.copyOf(3 * k), k)
    }

    fun majority(labels: ByteArray, w: Int, h: Int, k: Int): ByteArray {
        val out = ByteArray(labels.size)
        val counts = IntArray(k)
        for (y in 0 until h) {
            val y0 = if (y > 0) y - 1 else 0
            val y1 = if (y < h - 1) y + 1 else h - 1
            for (x in 0 until w) {
                val x0 = if (x > 0) x - 1 else 0
                val x1 = if (x < w - 1) x + 1 else w - 1
                counts.fill(0)
                for (yy in y0..y1) {
                    for (xx in x0..x1) counts[labels[yy * w + xx].toInt()]++
                }
                val p = y * w + x
                var best = labels[p].toInt()
                var bestCount = counts[best]
                for (c in 0 until k) {
                    if (counts[c] > bestCount) {
                        best = c
                        bestCount = counts[c]
                    }
                }
                out[p] = best.toByte()
            }
        }
        return out
    }

    fun components(labels: ByteArray, w: Int, h: Int): Components {
        val n = w * h
        val id = IntArray(n) { -1 }
        val areaAll = IntArray(n)
        val labelAll = ByteArray(n)
        val stack = IntArray(n)
        var count = 0
        for (p in 0 until n) {
            if (id[p] >= 0) continue
            val r = count++
            val lab = labels[p]
            labelAll[r] = lab
            var sp = 0
            stack[sp++] = p
            id[p] = r
            var area = 0
            while (sp > 0) {
                val q = stack[--sp]
                area++
                val qx = q % w
                if (qx > 0 && id[q - 1] < 0 && labels[q - 1] == lab) {
                    id[q - 1] = r
                    stack[sp++] = q - 1
                }
                if (qx < w - 1 && id[q + 1] < 0 && labels[q + 1] == lab) {
                    id[q + 1] = r
                    stack[sp++] = q + 1
                }
                if (q >= w && id[q - w] < 0 && labels[q - w] == lab) {
                    id[q - w] = r
                    stack[sp++] = q - w
                }
                if (q + w < n && id[q + w] < 0 && labels[q + w] == lab) {
                    id[q + w] = r
                    stack[sp++] = q + w
                }
            }
            areaAll[r] = area
        }
        return Components(id, count, areaAll.copyOf(count), labelAll.copyOf(count))
    }

    fun minRegionArea(longEdge: Int): Int {
        val s = longEdge / ColourSpec.MIN_REGION_REFERENCE_EDGE
        return floor(ColourSpec.MIN_REGION_BASE * s * s + 0.5).toInt()
    }

    private class IntList {
        var data = IntArray(4)
        var size = 0

        fun add(v: Int) {
            if (size == data.size) data = data.copyOf(size * 2)
            data[size++] = v
        }
    }

    fun mergeSmall(labels: ByteArray, w: Int, h: Int, minArea: Int, cents: DoubleArray): Int {
        if (minArea <= 1) return 0
        val comp = components(labels, w, h)
        val r = comp.count
        val parent = IntArray(r) { it }
        val area = comp.area
        val label = comp.label
        val lists = arrayOfNulls<IntList>(r)
        for (i in 0 until r) if (area[i] < minArea) lists[i] = IntList()
        val id = comp.id
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = y * w + x
                val a = id[p]
                if (x + 1 < w) {
                    val b = id[p + 1]
                    if (a != b) {
                        lists[a]?.add(b)
                        lists[b]?.add(a)
                    }
                }
                if (y + 1 < h) {
                    val b = id[p + w]
                    if (a != b) {
                        lists[a]?.add(b)
                        lists[b]?.add(a)
                    }
                }
            }
        }
        fun find(v: Int): Int {
            var x = v
            while (parent[x] != x) {
                parent[x] = parent[parent[x]]
                x = parent[x]
            }
            return x
        }
        val buckets = Array(minArea) { IntList() }
        for (i in 0 until r) if (area[i] < minArea) buckets[area[i]].add(i)
        val stamp = IntArray(r) { -1 }
        var merged = 0
        for (a in 1 until minArea) {
            val bucket = buckets[a]
            var bi = 0
            while (bi < bucket.size) {
                val s = bucket.data[bi]
                bi++
                if (parent[s] != s || area[s] != a) continue
                val own = lists[s] ?: IntList()
                val uniq = IntList()
                for (oi in 0 until own.size) {
                    val n = find(own.data[oi])
                    if (n == s || stamp[n] == s) continue
                    stamp[n] = s
                    uniq.add(n)
                }
                lists[s] = uniq
                if (uniq.size == 0) continue
                val ls = 3 * label[s]
                var t = -1
                var bestD = Double.POSITIVE_INFINITY
                for (ui in 0 until uniq.size) {
                    val n = uniq.data[ui]
                    val ln = 3 * label[n]
                    val d = deltaE00(cents[ls], cents[ls + 1], cents[ls + 2], cents[ln], cents[ln + 1], cents[ln + 2])
                    if (t < 0 || d < bestD || (d == bestD && (area[n] > area[t] || (area[n] == area[t] && n < t)))) {
                        bestD = d
                        t = n
                    }
                }
                parent[s] = t
                area[t] += area[s]
                merged++
                val fused = IntList()
                fused.add(s)
                for (ui in 0 until uniq.size) {
                    val n = uniq.data[ui]
                    if (n != t && label[n] == label[t]) {
                        parent[n] = t
                        area[t] += area[n]
                        fused.add(n)
                    }
                }
                if (area[t] < minArea) {
                    val into = lists[t] ?: IntList()
                    for (fi in 0 until fused.size) {
                        val from = lists[fused.data[fi]] ?: continue
                        for (vi in 0 until from.size) into.add(from.data[vi])
                    }
                    lists[t] = into
                    buckets[area[t]].add(t)
                }
                for (fi in 0 until fused.size) lists[fused.data[fi]] = null
            }
        }
        for (p in labels.indices) labels[p] = label[find(id[p])]
        return merged
    }

    private class MapBuild(val vertices: IntArray, val edges: List<Edge>)

    private fun buildEdges(regionOf: IntArray, w: Int, h: Int, params: FitParams): MapBuild {
        val w1 = w + 1
        fun reg(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= w || y >= h) -1 else regionOf[y * w + x]
        val hcCount = w * (h + 1)
        val hc = BooleanArray(hcCount)
        val vc = BooleanArray(w1 * h)
        for (y in 0..h) for (x in 0 until w) if (reg(x, y - 1) != reg(x, y)) hc[y * w + x] = true
        for (y in 0 until h) for (x in 0..w) if (reg(x - 1, y) != reg(x, y)) vc[y * w1 + x] = true
        fun has(x: Int, y: Int, d: Int): Boolean = when (d) {
            0 -> x < w && hc[y * w + x]
            1 -> y < h && vc[y * w1 + x]
            2 -> x > 0 && hc[y * w + x - 1]
            else -> y > 0 && vc[(y - 1) * w1 + x]
        }
        fun crack(x: Int, y: Int, d: Int): Int = when (d) {
            0 -> y * w + x
            2 -> y * w + x - 1
            1 -> hcCount + y * w1 + x
            else -> hcCount + (y - 1) * w1 + x
        }
        fun leftOf(x: Int, y: Int, d: Int): Int = when (d) {
            0 -> reg(x, y - 1)
            1 -> reg(x, y)
            2 -> reg(x - 1, y)
            else -> reg(x - 1, y - 1)
        }
        fun rightOf(x: Int, y: Int, d: Int): Int = when (d) {
            0 -> reg(x, y)
            1 -> reg(x - 1, y)
            2 -> reg(x - 1, y - 1)
            else -> reg(x, y - 1)
        }
        val used = BooleanArray(hcCount + w1 * h)
        val vertexOf = IntArray(w1 * (h + 1)) { -1 }
        val verts = IntList()
        for (y in 0..h) {
            for (x in 0..w) {
                var degree = 0
                for (d in 0 until 4) if (has(x, y, d)) degree++
                val corner = (x == 0 || x == w) && (y == 0 || y == h)
                if (degree >= 3 || corner) {
                    vertexOf[y * w1 + x] = verts.size / 2
                    verts.add(x)
                    verts.add(y)
                }
            }
        }
        val edges = ArrayList<Edge>()
        fun trace(sx: Int, sy: Int, d: Int, closed: Boolean) {
            val pts = IntList()
            pts.add(sx)
            pts.add(sy)
            var cx = sx
            var cy = sy
            var dir = d
            val left = leftOf(sx, sy, d)
            val right = rightOf(sx, sy, d)
            while (true) {
                used[crack(cx, cy, dir)] = true
                cx += DX[dir]
                cy += DY[dir]
                pts.add(cx)
                pts.add(cy)
                if (vertexOf[cy * w1 + cx] >= 0) break
                val back = (dir + 2) and 3
                for (nd in 0 until 4) {
                    if (nd != back && has(cx, cy, nd)) {
                        dir = nd
                        break
                    }
                }
            }
            val corners = pts.data.copyOf(pts.size)
            var area2 = 0L
            var i = 0
            while (i + 3 < corners.size) {
                area2 += corners[i].toLong() * corners[i + 3] - corners[i + 2].toLong() * corners[i + 1]
                i += 2
            }
            edges.add(
                Edge(
                    start = vertexOf[sy * w1 + sx],
                    end = vertexOf[cy * w1 + cx],
                    left = left,
                    right = right,
                    closed = closed,
                    firstDir = d,
                    lastDir = dir,
                    corners = corners,
                    area2 = area2,
                    path = fitEdge(corners, closed, params),
                )
            )
        }
        val fixed = verts.size / 2
        for (v in 0 until fixed) {
            val x = verts.data[2 * v]
            val y = verts.data[2 * v + 1]
            for (d in 0 until 4) if (has(x, y, d) && !used[crack(x, y, d)]) trace(x, y, d, false)
        }
        for (y in 0..h) {
            for (x in 0..w) {
                for (d in 0 until 4) {
                    if (!has(x, y, d) || used[crack(x, y, d)]) continue
                    if (vertexOf[y * w1 + x] < 0) {
                        vertexOf[y * w1 + x] = verts.size / 2
                        verts.add(x)
                        verts.add(y)
                    }
                    trace(x, y, d, true)
                }
            }
        }
        return MapBuild(verts.data.copyOf(verts.size), edges)
    }

    private fun fitEdge(corners: IntArray, closed: Boolean, params: FitParams): VecPath {
        val count = if (closed) corners.size / 2 - 1 else corners.size / 2
        var pts: List<VecPoint> = List(count) { i -> VecPoint(corners[2 * i].toFloat(), corners[2 * i + 1].toFloat()) }
        if (params.smoothIterations > 0 && pts.size >= 3) pts = Smooth.chaikin(pts, params.smoothIterations, closed)
        val dense = pts
        pts = Simplify.removeCollinear(pts, COLLINEAR_TOLERANCE)
        if (params.simplify > 0f) pts = Simplify.douglasPeucker(pts, params.simplify)
        return BezierFit.fitPath(pts, params.fitError, closed && pts.size >= 3, params.corner, null, true, true, dense)
    }

    private fun startOf(e: Edge, reversed: Boolean): Int = if (reversed) e.end else e.start

    private fun endOf(e: Edge, reversed: Boolean): Int = if (reversed) e.start else e.end

    private fun leaving(e: Edge, reversed: Boolean): Int = if (reversed) (e.lastDir + 2) and 3 else e.firstDir

    private fun arriving(e: Edge, reversed: Boolean): Int = if (reversed) (e.firstDir + 2) and 3 else e.lastDir

    private fun assembleRings(refs: List<EdgeRef>, edges: List<Edge>): List<List<EdgeRef>> {
        val byStart = HashMap<Int, IntList>()
        for (i in refs.indices) {
            val v = startOf(edges[refs[i].edge], refs[i].reversed)
            byStart.getOrPut(v) { IntList() }.add(i)
        }
        val taken = BooleanArray(refs.size)
        val rings = ArrayList<List<EdgeRef>>()
        for (i in refs.indices) {
            if (taken[i]) continue
            taken[i] = true
            val ring = ArrayList<EdgeRef>()
            ring.add(refs[i])
            val home = startOf(edges[refs[i].edge], refs[i].reversed)
            var cur = i
            while (true) {
                val e = edges[refs[cur].edge]
                val v = endOf(e, refs[cur].reversed)
                val din = arriving(e, refs[cur].reversed)
                var next = -1
                var rank = 5
                val candidates = byStart[v]
                if (candidates != null) {
                    for (ci in 0 until candidates.size) {
                        val j = candidates.data[ci]
                        if (taken[j]) continue
                        val out = leaving(edges[refs[j].edge], refs[j].reversed)
                        val rr = (out - din + 5) and 3
                        if (rr < rank) {
                            rank = rr
                            next = j
                        }
                    }
                }
                if (v == home) {
                    val out = leaving(edges[refs[i].edge], refs[i].reversed)
                    val rr = (out - din + 5) and 3
                    if (next < 0 || rr < rank) break
                }
                if (next < 0) break
                taken[next] = true
                ring.add(refs[next])
                cur = next
            }
            rings.add(ring)
        }
        return rings
    }

    private fun ringArea2(ring: List<EdgeRef>, edges: List<Edge>): Long {
        var a = 0L
        for (ref in ring) a += if (ref.reversed) -edges[ref.edge].area2 else edges[ref.edge].area2
        return a
    }

    private fun ringPath(ring: List<EdgeRef>, edges: List<Edge>, reversedCache: Array<VecPath?>, id: String): VecPath {
        val segs = ArrayList<VecSeg>()
        var start: VecPoint? = null
        for (ref in ring) {
            var path = edges[ref.edge].path
            if (ref.reversed) {
                val cached = reversedCache[ref.edge] ?: path.reversed().also { reversedCache[ref.edge] = it }
                path = cached
            }
            if (start == null) start = path.start
            segs.addAll(path.segments)
        }
        return VecPath(start ?: VecPoint(0f, 0f), segs, true, id)
    }

    fun ringPathOf(ring: List<EdgeRef>, edges: List<Edge>): VecPath = ringPath(ring, edges, arrayOfNulls(edges.size), "")

    private fun greyLightness(v: Double): Double {
        val c = (if (v < 0.0) 0.0 else if (v > 255.0) 255.0 else v) / 255.0
        return snap(116.0 * labF(snap(if (c <= 0.04045) c / 12.92 else DetMath.pow((c + 0.055) / 1.055, 2.4))) - 16.0)
    }

    fun evenLightness(lab: DoubleArray, w: Int, h: Int, l: Flatten.Lighting) {
        val rows = Flatten.BackgroundRows(l)
        val dark = l.lightOnDark
        val target = greyLightness(if (dark) 255.0 - NoiseSpec.FLATTEN_TARGET else NoiseSpec.FLATTEN_TARGET)
        val floor = greyLightness(if (dark) 255.0 - NoiseSpec.FLATTEN_FLOOR else NoiseSpec.FLATTEN_FLOOR)
        for (y in 0 until h) {
            val row = rows.fill(y)
            for (x in 0 until w) {
                val i = 3 * (y * w + x)
                val ground = greyLightness(row[x])
                val v = lab[i]
                val o = if (dark) {
                    100.0 - ((100.0 - v) / (if (100.0 - ground > 100.0 - floor) 100.0 - ground else 100.0 - floor)) * (100.0 - target)
                } else {
                    (v / (if (ground > floor) ground else floor)) * target
                }
                lab[i] = snap(if (o < 0.0) 0.0 else if (o > 100.0) 100.0 else o)
            }
        }
    }

    fun trace(src: RgbaImage, params: FitParams, longEdge: Int, lighting: Flatten.Lighting? = null): Result {
        val w = src.width
        val h = src.height
        val n = w * h
        val lab = toLab(src)
        if (lighting != null) evenLightness(lab, w, h, lighting)
        val smooth = bilateral(lab, w, h)
        val (cents, k) = palette(smooth, n, params.colours)
        var labels = ByteArray(n)
        for (p in 0 until n) labels[p] = nearest(smooth, 3 * p, cents, k).toByte()
        for (pass in 0 until ColourSpec.MAJORITY_PASSES) labels = majority(labels, w, h, k)
        val minArea = minRegionArea(longEdge)
        val merged = mergeSmall(labels, w, h, minArea, cents)
        val comp = components(labels, w, h)
        val built = buildEdges(comp.id, w, h, params)
        val edges = built.edges
        val refsOf = List(comp.count) { ArrayList<EdgeRef>() }
        for (e in edges.indices) {
            if (edges[e].left >= 0) refsOf[edges[e].left].add(EdgeRef(e, false))
            if (edges[e].right >= 0) refsOf[edges[e].right].add(EdgeRef(e, true))
        }
        val regions = ArrayList<Region>(comp.count)
        for (r in 0 until comp.count) {
            val rings = assembleRings(refsOf[r], edges)
            var outer = 0
            for (i in 1 until rings.size) if (ringArea2(rings[i], edges) < ringArea2(rings[outer], edges)) outer = i
            val ordered = if (rings.isNotEmpty()) listOf(rings[outer]) + rings.filterIndexed { i, _ -> i != outer } else rings
            val enclosed = if (rings.isNotEmpty()) -ringArea2(rings[outer], edges).toDouble() / 2.0 else 0.0
            regions.add(Region(r, comp.label[r].toInt(), comp.area[r], enclosed, ordered))
        }
        val order = (0 until comp.count).sortedWith { a, b ->
            if (regions[b].enclosed != regions[a].enclosed) regions[b].enclosed.compareTo(regions[a].enclosed) else a.compareTo(b)
        }
        val colours = List(k) { c -> argbOfLab(cents[3 * c], cents[3 * c + 1], cents[3 * c + 2]) }
        val reversedCache = arrayOfNulls<VecPath>(edges.size)
        val shapes = ArrayList<VecShape>()
        val usedColours = BooleanArray(k)
        for (r in order) {
            val region = regions[r]
            usedColours[region.label] = true
            val style = VecStyle(stroke = null, fill = colours[region.label], fillRule = FillRule.EVENODD, opacity = 1f)
            for (ring in region.rings) shapes.add(VecShape(ringPath(ring, edges, reversedCache, "r$r"), style))
        }
        return Result(
            width = w,
            height = h,
            paletteLab = cents,
            palette = colours,
            automatic = params.colours == 0,
            labels = labels,
            regionOf = comp.id,
            vertices = built.vertices,
            edges = edges,
            regions = regions,
            order = order.toIntArray(),
            shapes = shapes,
            minRegionArea = minArea,
            merged = merged,
            coloursUsed = usedColours.count { it },
        )
    }

    fun boundaryMask(result: Result): Mask {
        val w = result.width
        val h = result.height
        val id = result.regionOf
        val data = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = y * w + x
                val r = id[p]
                if ((x > 0 && id[p - 1] != r) || (x + 1 < w && id[p + 1] != r) || (y > 0 && id[p - w] != r) || (y + 1 < h && id[p + w] != r)) {
                    data[p] = true
                }
            }
        }
        return Mask(w, h, data)
    }

    fun describe(result: Result): List<String> {
        val notes = ArrayList<String>()
        val colours = if (result.coloursUsed == 1) "1 colour" else "${result.coloursUsed} colours"
        val how = if (result.automatic) "chosen automatically" else "as set"
        val regions = if (result.regions.size == 1) "1 region" else "${result.regions.size} regions"
        val borders = if (result.edges.size == 1) "1 border" else "${result.edges.size} borders"
        notes.add("Colour regions: $colours ($how), $regions and $borders, each border traced once and shared by the regions on either side.")
        if (result.merged > 0) {
            val merged = if (result.merged == 1) "1 region" else "${result.merged} regions"
            notes.add("Merged $merged smaller than ${result.minRegionArea} px into the neighbour closest in colour.")
        }
        return notes
    }
}
