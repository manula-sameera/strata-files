package dev.strata.files.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class GestureRecognizerTest {
    /** Polyline through [corners], densely sampled, in screen pixels. */
    private fun shape(vararg corners: Pair<Float, Float>, steps: Int = 20): List<Point> =
        corners.toList().zipWithNext().flatMap { (a, b) ->
            (0 until steps).map { i -> val t = i / steps.toFloat(); Point(a.first + (b.first - a.first) * t, a.second + (b.second - a.second) * t) }
        } + Point(corners.last().first, corners.last().second)

    private fun circle(r: Float = 200f) = (0..60).map { i -> val a = 2 * PI * i / 60; Point((300 + r * cos(a)).toFloat(), (300 + r * sin(a)).toFloat()) }

    private fun List<Point>.scaled(f: Float, dx: Float = 0f, dy: Float = 0f) = map { Point(it.x * f + dx, it.y * f + dy) }
    private fun List<Point>.jitter(amount: Float, seed: Int = 1): List<Point> {
        val r = Random(seed)
        return map { Point(it.x + (r.nextFloat() - 0.5f) * amount, it.y + (r.nextFloat() - 0.5f) * amount) }
    }

    private val L = shape(0f to 0f, 0f to 400f, 300f to 400f)
    private val seven = shape(0f to 0f, 300f to 0f, 300f to 400f)
    private val Z = shape(0f to 0f, 300f to 0f, 0f to 300f, 300f to 300f)
    private val check = shape(0f to 150f, 100f to 300f, 400f to 0f)
    private val hLine = shape(0f to 0f, 400f to 0f)
    private val vLine = shape(0f to 0f, 0f to 400f)

    private val recognizer = GestureRecognizer(
        listOf("L" to L, "7" to seven, "Z" to Z, "check" to check, "circle" to circle(), "h" to hLine, "v" to vLine)
            .map { (id, pts) -> GestureTemplate(id, GestureRecognizer.normalize(pts)) },
    )

    @Test fun recognisesSloppyRedrawsAtAnySizeAndPlace() {
        assertEquals("L", recognizer.recognize(L.scaled(0.5f, 100f, 900f).jitter(15f))?.id)
        assertEquals("7", recognizer.recognize(seven.scaled(1.3f, 40f, 0f).jitter(20f, 2))?.id)
        assertEquals("Z", recognizer.recognize(Z.jitter(20f, 3))?.id)
        assertEquals("check", recognizer.recognize(check.scaled(0.7f).jitter(15f, 4))?.id)
        assertEquals("circle", recognizer.recognize(circle(120f).jitter(15f, 5))?.id)
        assertEquals("h", recognizer.recognize(hLine.scaled(0.6f, 50f, 50f))?.id)
        assertEquals("v", recognizer.recognize(vLine.jitter(10f, 6))?.id)
    }

    @Test fun directionDoesNotMatter() {
        assertEquals("L", recognizer.recognize(L.asReversed())?.id)
        assertEquals("Z", recognizer.recognize(Z.asReversed().jitter(10f))?.id)
    }

    @Test fun rejectsTapsAndUnknownShapes() {
        assertNull(recognizer.recognize(listOf(Point(10f, 10f), Point(12f, 11f))))
        val spiral = (0..200).map { i -> val a = i / 10.0; Point((300 + a * 20 * cos(a)).toFloat(), (300 + a * 20 * sin(a)).toFloat()) }
        assertNull(recognizer.recognize(spiral))
        val onlyL = GestureRecognizer(listOf(GestureTemplate("L", GestureRecognizer.normalize(L))))
        assertNull(onlyL.recognize(circle()))
        assertNull(onlyL.recognize(Z))
    }

    @Test fun normalizeAndCodec() {
        val n = GestureRecognizer.normalize(L)
        assertEquals(GestureRecognizer.SAMPLES, n.size)
        val maxSide = maxOf(n.maxOf { it.x } - n.minOf { it.x }, n.maxOf { it.y } - n.minOf { it.y })
        assertEquals(1f, maxSide, 0.02f)
        assertEquals(0f, n.sumOf { it.x.toDouble() }.toFloat(), 1e-3f)
        val back = GestureRecognizer.decode(GestureRecognizer.encode(n))
        assertEquals(n.size, back.size)
        assertTrue(GestureRecognizer.score(n, back) > 0.99f)
        assertEquals(emptyList<Point>(), GestureRecognizer.decode("x;1,2,3"))
    }
}
