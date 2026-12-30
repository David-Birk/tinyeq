package com.tinyeq

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// Auswertung einer Messung: Mikrofon-Kalibrierung anwenden und passende Bänder finden.

/** Ziel im Raum: Lautsprecher fallen zum Hochton hin ab; ganz gerade klingt zu hell. */
private const val TILT_DB_PER_OCTAVE = -0.8
/** Auslöschungen lassen sich nicht wegregeln, deshalb wird kaum angehoben. */
private const val MAX_BOOST = 3.0
private const val MAX_CUT = -12.0
/** So weit unter dem Ziel endet der Lautsprecher; darunter wird nicht angehoben. */
private const val ROLLOFF_DB = 10.0
/** Kleinere Abweichungen bleiben, wie sie sind. */
private const val GOOD_ENOUGH_DB = 1.0
private val AUTO_Q = 0.5..8.0

/** Stützstellen des Daemons (`measure.rs`): [count] Punkte, logarithmisch von 20 Hz bis 20 kHz. */
fun measureFreqs(count: Int): List<Double> = List(count) { 20.0 * 1000.0.pow(it / (count - 1.0)) }

/** Frequenzgang eines Mikrofons aus einer Kalibrierdatei (Hz, dB), wie sie auch REW liest. */
class Calibration(private val points: List<Pair<Double, Double>>) {
    /** Was das Mikrofon bei [freq] zu viel anzeigt; außerhalb der Tabelle gilt der Randwert. */
    fun db(freq: Double): Double {
        val next = points.indexOfFirst { it.first >= freq }
        if (next <= 0) return (if (next == 0) points.first() else points.last()).second
        val (f0, d0) = points[next - 1]
        val (f1, d1) = points[next]
        return d0 + (d1 - d0) * ln(freq / f0) / ln(f1 / f0)
    }

    companion object {
        /** Null, wenn der Text keine Kalibrierdatei ist. Kopfzeilen und Phase werden übergangen. */
        fun parse(text: String): Calibration? {
            val points = text.lineSequence().mapNotNull { line ->
                // Bei Tab oder Semikolon als Trenner ist ein Komma das Dezimalzeichen.
                val plain = if ('\t' in line || ';' in line) line.replace(',', '.') else line
                val numbers = plain.trim().split(Regex("[\\s,;]+")).map { it.toDoubleOrNull() }
                val freq = numbers[0] ?: return@mapNotNull null
                val db = numbers.getOrNull(1) ?: return@mapNotNull null
                (freq to db).takeIf { freq > 0 && freq.isFinite() && abs(db) <= 60 }
            }.toList().distinctBy { it.first }.sortedBy { it.first }
            // Eine echte Datei deckt den Hörbereich ab, das hält zufällige Zahlen fern.
            return if (points.size >= 5 && points.last().first / points.first().first > 50) Calibration(points) else null
        }
    }
}

/** Messung ohne die Fehler des Mikrofons. */
fun List<Float>.corrected(calibration: Calibration?): List<Double> {
    val freqs = measureFreqs(size)
    return mapIndexed { i, db -> db - (calibration?.db(freqs[i]) ?: 0.0) }
}

/** Zielkurve auf der Lautstärke der Messung im Mittelton. */
fun targetCurve(measured: List<Double>): List<Double> {
    val freqs = measureFreqs(measured.size)
    val tilt = freqs.map { TILT_DB_PER_OCTAVE * log2(it / 1000) }
    val middle = measured.indices.filter { freqs[it] in 200.0..2000.0 }.map { measured[it] - tilt[it] }.sorted()
    return tilt.map { it + middle[middle.size / 2] }
}

/**
 * Bänder, die [measured] bis [upTo] Hz an die Zielkurve heranführen. Es kommen so viele Peaks
 * zum Einsatz wie nötig; die übrigen Bänder aus [current] werden neutral.
 */
fun suggestBands(measured: List<Double>, current: List<Band>, upTo: Double): List<Band> {
    val freqs = measureFreqs(measured.size)
    val want = correction(measured, freqs, upTo)
    val filters = mutableListOf<Filter>()
    fun residual(without: Filter? = null): DoubleArray {
        val coeffs = filters.filter { it !== without }.map { it.coeffs() }
        return DoubleArray(want.size) { want[it] - coeffs.responseDb(freqs[it]) }
    }
    while (filters.size < current.size) {
        val rest = residual()
        val worst = freqs.indices.filter { freqs[it] <= upTo }.maxByOrNull { abs(rest[it]) } ?: break
        if (abs(rest[worst]) < GOOD_ENOUGH_DB) break
        filters += Filter(freqs[worst], rest[worst].coerceIn(MAX_CUT, MAX_BOOST), startQ(rest, freqs, worst))
        // Jedes neue Band verschiebt, was für die anderen am besten ist.
        for (i in filters.indices.reversed()) filters[i] = filters[i].tune(residual(without = filters[i]), freqs, upTo)
    }
    val used = filters.filter { abs(it.gain) >= 0.3 }.sortedBy { it.freq }.map {
        Band(BandType.PEAK, round(it.freq, 10), round(it.gain, 10), round(it.q, 100), true)
    }
    return used + current.drop(used.size).map { Band(BandType.PEAK, it.freq, 0f, 1f, true) }
}

/** Gewünschte Korrektur in dB je Stützstelle; über [upTo] soll nichts passieren. */
private fun correction(measured: List<Double>, freqs: List<Double>, upTo: Double): DoubleArray {
    val target = targetCurve(measured)
    // Fürs Anheben zählt nur, was auf 1/3 Oktave fehlt, nicht die Tiefe schmaler Löcher.
    val broad = measured.indices.map { i ->
        val near = freqs.indices.filter { abs(log2(freqs[it] / freqs[i])) <= 1 / 6.0 }
        near.sumOf { measured[it] } / near.size
    }
    val lowest = broad.indices.firstOrNull { broad[it] > target[it] - ROLLOFF_DB } ?: broad.size
    val highest = broad.indices.lastOrNull { broad[it] > target[it] - ROLLOFF_DB } ?: -1
    return DoubleArray(measured.size) { i ->
        val cut = target[i] - measured[i]
        when {
            freqs[i] > upTo -> 0.0
            cut <= 0 -> max(cut, MAX_CUT)
            i !in lowest..highest -> 0.0
            else -> min(target[i] - broad[i], MAX_BOOST).coerceIn(0.0, cut)
        }
    }
}

private data class Filter(val freq: Double, val gain: Double, val q: Double) {
    fun coeffs() = Coeffs.design(BandType.PEAK, freq, gain, q)

    /** Sucht rund um diese Werte die, bei denen von [rest] am wenigsten übrig bleibt. */
    fun tune(rest: DoubleArray, freqs: List<Double>, upTo: Double): Filter {
        fun cost(filter: Filter): Double {
            val coeffs = filter.coeffs()
            return freqs.indices.sumOf { (rest[it] - coeffs.magnitudeDb(freqs[it])).pow(2) }
        }
        var best = this
        var lowest = cost(this)
        for (step in listOf(1.0, 0.5, 0.25, 0.1)) {
            for (sign in listOf(step, -step)) {
                for (next in listOf<(Filter) -> Filter>(
                    { it.copy(freq = (it.freq * 2.0.pow(sign / 6)).coerceIn(20.0, upTo)) },
                    { it.copy(gain = (it.gain + sign * 2).coerceIn(MAX_CUT, MAX_BOOST)) },
                    { it.copy(q = (it.q * 2.0.pow(sign)).coerceIn(AUTO_Q)) },
                )) {
                    // In dieselbe Richtung weiter, solange es besser wird.
                    while (true) {
                        val candidate = next(best)
                        val cost = cost(candidate)
                        if (cost >= lowest) break
                        best = candidate
                        lowest = cost
                    }
                }
            }
        }
        return best
    }
}

/** Güte aus der Breite, auf der die Abweichung noch mindestens halb so groß ist. */
private fun startQ(rest: DoubleArray, freqs: List<Double>, peak: Int): Double {
    fun belongs(i: Int) = rest[i] / rest[peak] > 0.5
    var lo = peak
    var hi = peak
    while (lo > 0 && belongs(lo - 1)) lo--
    while (hi < rest.lastIndex && belongs(hi + 1)) hi++
    return (freqs[peak] / max(freqs[hi] - freqs[lo], 1.0)).coerceIn(AUTO_Q)
}

private fun round(value: Double, steps: Int) = (value * steps).roundToInt().toFloat() / steps
