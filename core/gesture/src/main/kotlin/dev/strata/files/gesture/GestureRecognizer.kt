package dev.strata.files.gesture

import kotlin.math.hypot
import kotlin.math.max

data class Point(val x: Float, val y: Float)

/** A saved shape, already [GestureRecognizer.normalize]d. */
data class GestureTemplate(val id: String, val points: List<Point>)

data class GestureMatch(val id: String, val score: Float)

/**
 * Recognises single-stroke drawings against saved templates.
 *
 * Every stroke is resampled to [SAMPLES] evenly spaced points, scaled uniformly so its larger side is 1 and moved so
 * its centroid is at the origin. Two strokes are compared by the mean distance between matching points; a template
 * is also tried in reverse so the drawing direction doesn't matter. Orientation does: an "L" and a "7" differ.
 */
class GestureRecognizer(private val templates: List<GestureTemplate>, private val minScore: Float = DEFAULT_MIN_SCORE) {

    /** Best template scoring at least the threshold, or null (also for taps and scribbles too small to compare). */
    fun recognize(stroke: List<Point>): GestureMatch? {
        if (pathLength(stroke) < MIN_LENGTH_PX || templates.isEmpty()) return null
        val s = normalize(stroke)
        return templates
            .map { t -> GestureMatch(t.id, score(s, t.points)) }
            .maxByOrNull { it.score }
            ?.takeIf { it.score >= minScore }
    }

    companion object {
        const val SAMPLES = 48
        const val DEFAULT_MIN_SCORE = 0.78f
        /** Strokes shorter than this (in input pixels) are treated as taps. */
        const val MIN_LENGTH_PX = 40f

        fun normalize(raw: List<Point>): List<Point> {
            require(raw.size >= 2) { "a gesture needs at least two points" }
            val pts = resample(raw, SAMPLES)
            val minX = pts.minOf { it.x }
            val maxX = pts.maxOf { it.x }
            val minY = pts.minOf { it.y }
            val maxY = pts.maxOf { it.y }
            val size = max(maxX - minX, maxY - minY).takeIf { it > 0f } ?: 1f
            val cx = pts.sumOf { it.x.toDouble() }.toFloat() / pts.size
            val cy = pts.sumOf { it.y.toDouble() }.toFloat() / pts.size
            return pts.map { Point((it.x - cx) / size, (it.y - cy) / size) }
        }

        /** 1 for identical shapes, falling to 0 as the mean point distance reaches half the shape's size. */
        fun score(a: List<Point>, b: List<Point>): Float {
            if (a.size != b.size) return 0f
            val d = minOf(meanDistance(a, b), meanDistance(a, b.asReversed()))
            return (1f - d / 0.5f).coerceIn(0f, 1f)
        }

        private fun meanDistance(a: List<Point>, b: List<Point>): Float {
            var sum = 0.0
            for (i in a.indices) sum += hypot((a[i].x - b[i].x).toDouble(), (a[i].y - b[i].y).toDouble())
            return (sum / a.size).toFloat()
        }

        fun pathLength(pts: List<Point>): Float {
            var len = 0f
            for (i in 1 until pts.size) len += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            return len
        }

        /** [n] points spaced evenly along the stroke. */
        internal fun resample(pts: List<Point>, n: Int): List<Point> {
            val interval = pathLength(pts) / (n - 1)
            if (interval == 0f) return List(n) { pts.first() }
            val src = pts.toMutableList()
            val out = mutableListOf(src[0])
            var acc = 0f
            var i = 1
            while (i < src.size) {
                val d = hypot(src[i].x - src[i - 1].x, src[i].y - src[i - 1].y)
                if (acc + d >= interval && d > 0f) {
                    val t = (interval - acc) / d
                    val q = Point(src[i - 1].x + t * (src[i].x - src[i - 1].x), src[i - 1].y + t * (src[i].y - src[i - 1].y))
                    out += q
                    src.add(i, q)
                    acc = 0f
                } else {
                    acc += d
                }
                i++
            }
            while (out.size < n) out += src.last()
            return out.take(n)
        }

        /** Compact text form for storage: `x,y;x,y;...` with three decimals. */
        fun encode(points: List<Point>): String = points.joinToString(";") { "%.3f,%.3f".format(java.util.Locale.ROOT, it.x, it.y) }

        fun decode(text: String): List<Point> = text.split(';').mapNotNull { pair ->
            val xy = pair.split(',')
            if (xy.size != 2) null else {
                val x = xy[0].toFloatOrNull()
                val y = xy[1].toFloatOrNull()
                if (x == null || y == null) null else Point(x, y)
            }
        }
    }
}
