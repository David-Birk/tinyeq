package com.tinyeq

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

const val SAMPLE_RATE = 48_000.0

/** RBJ-Cookbook-Biquad, dieselben Formeln wie src/dsp.rs im Daemon. */
data class Coeffs(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {

    fun magnitudeDb(freq: Double, fs: Double = SAMPLE_RATE): Double {
        val w = 2 * PI * freq / fs
        val c1 = cos(w)
        val s1 = sin(w)
        val c2 = cos(2 * w)
        val s2 = sin(2 * w)
        val numRe = b0 + b1 * c1 + b2 * c2
        val numIm = -(b1 * s1 + b2 * s2)
        val denRe = 1 + a1 * c1 + a2 * c2
        val denIm = -(a1 * s1 + a2 * s2)
        val power = (numRe * numRe + numIm * numIm) / (denRe * denRe + denIm * denIm)
        return 10 * log10(max(power, 1e-24))
    }

    companion object {
        fun design(type: BandType, freq: Double, gainDb: Double, q: Double, fs: Double = SAMPLE_RATE): Coeffs {
            val f = freq.coerceIn(1.0, fs * 0.49)
            val w0 = 2 * PI * f / fs
            val sn = sin(w0)
            val cs = cos(w0)
            val alpha = sn / (2 * q)
            val a = 10.0.pow(gainDb / 40)
            val shelf = 2 * sqrt(a) * alpha

            // b0, b1, b2, a0, a1, a2
            val c = when (type) {
                BandType.PEAK -> doubleArrayOf(
                    1 + alpha * a, -2 * cs, 1 - alpha * a,
                    1 + alpha / a, -2 * cs, 1 - alpha / a,
                )
                BandType.LOW_SHELF -> doubleArrayOf(
                    a * ((a + 1) - (a - 1) * cs + shelf),
                    2 * a * ((a - 1) - (a + 1) * cs),
                    a * ((a + 1) - (a - 1) * cs - shelf),
                    (a + 1) + (a - 1) * cs + shelf,
                    -2 * ((a - 1) + (a + 1) * cs),
                    (a + 1) + (a - 1) * cs - shelf,
                )
                BandType.HIGH_SHELF -> doubleArrayOf(
                    a * ((a + 1) + (a - 1) * cs + shelf),
                    -2 * a * ((a - 1) + (a + 1) * cs),
                    a * ((a + 1) + (a - 1) * cs - shelf),
                    (a + 1) - (a - 1) * cs + shelf,
                    2 * ((a - 1) - (a + 1) * cs),
                    (a + 1) - (a - 1) * cs - shelf,
                )
                BandType.LOW_PASS -> doubleArrayOf(
                    (1 - cs) / 2, 1 - cs, (1 - cs) / 2,
                    1 + alpha, -2 * cs, 1 - alpha,
                )
                BandType.HIGH_PASS -> doubleArrayOf(
                    (1 + cs) / 2, -(1 + cs), (1 + cs) / 2,
                    1 + alpha, -2 * cs, 1 - alpha,
                )
                BandType.NOTCH -> doubleArrayOf(
                    1.0, -2 * cs, 1.0,
                    1 + alpha, -2 * cs, 1 - alpha,
                )
            }
            val a0 = c[3]
            return Coeffs(c[0] / a0, c[1] / a0, c[2] / a0, c[4] / a0, c[5] / a0)
        }
    }
}

fun Band.coeffs(): Coeffs = Coeffs.design(type, freq.toDouble(), gain.toDouble(), q.toDouble())

/** Koeffizienten aller aktiven Bänder, einmal berechnen und dann für viele Frequenzen nutzen. */
fun List<Band>.activeCoeffs(): List<Coeffs> = filter { it.enabled }.map { it.coeffs() }

fun List<Coeffs>.responseDb(freq: Double): Double = sumOf { it.magnitudeDb(freq) }

/** Preamp, der den höchsten Boost der Kurve ausgleicht (nie positiv), wie im Daemon. */
fun suggestedPreamp(bands: List<Band>): Float {
    val coeffs = bands.activeCoeffs()
    val lo = ln(20.0)
    val hi = ln(20_000.0)
    val grid = (0 until 256).map { exp(lo + (hi - lo) * it / 255) }
    val centers = bands.filter { it.enabled }.map { it.freq.toDouble() }
    val peak = (grid + centers).maxOf { coeffs.responseDb(it) }
    return min(-peak, 0.0).toFloat()
}

/** Auto-Gain für beide Kanäle: der Kanal mit dem höchsten Boost entscheidet, wie im Daemon. */
fun EqState.suggestedPreamp(): Float = channels.minOf { suggestedPreamp(it) }
