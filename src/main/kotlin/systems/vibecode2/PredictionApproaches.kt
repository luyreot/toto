package systems.vibecode2

/**
 * Builds on the existing PatternAnalyzer / frequencyTable / filterByYears code.
 * Implements:
 *   Approach 1: dynamic top-N pattern selection (by cumulative coverage,
 *               never a hardcoded N) + a constrained number generator.
 *   Approach 2: Markov chains per category, fine-grained AND coarsened,
 *               each with a chi-square independence test.
 *   Occurrence rule: a candidate number is only allowed if its own average
 *               occurrences-per-year (within the years selected by
 *               yearFilter) is at or below the overall average
 *               occurrences-per-year across all numbers in that same span.
 */

import model.Draw
import model.TotoType
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.random.Random

// =====================================================================
// Coarse state extensions (used only by Approach 2's coarse chains)
// =====================================================================

/** Count of even numbers in the draw (0..size). Collapses 64 Odd/Even
 *  patterns (6x49) down to 7 states. */
fun PatternAnalyzer.oddEvenCount(draw: Draw): Int =
    draw.numbers.count { it % 2 == 0 }

/** Number of distinct groups represented in the draw (1..min(size, groupCount)).
 *  Note: a "count per group" representation would NOT actually coarsen the
 *  Group pattern, because group index is monotonic non-decreasing across the
 *  sorted draw by construction - the full ordered pattern already IS the
 *  multiset of group counts. "Distinct groups hit" is a genuinely coarser
 *  statistic. */
fun PatternAnalyzer.groupSpread(draw: Draw): Int =
    draw.numbers.map { classifyGroup(it) }.toSet().size

// =====================================================================
// Number occurrence analysis (per year, for whichever years yearFilter
// has already selected into the `draws` list passed into each approach)
// =====================================================================

object NumberOccurrenceAnalyzer {

    /** occurrence[number][year] = how many times that number was drawn
     *  that year, within the given draws. */
    fun occurrencesByYear(draws: List<Draw>, totoType: TotoType): Map<Int, Map<Int, Int>> {
        val result = (1..totoType.totalNumbers).associateWith { mutableMapOf<Int, Int>() }
        draws.forEach { draw ->
            draw.numbers.forEach { n ->
                val yearMap = result.getValue(n)
                yearMap[draw.year] = (yearMap[draw.year] ?: 0) + 1
            }
        }
        return result
    }

    /** Total occurrence count of each number, summed across all given draws
     *  (i.e. across whichever years yearFilter has already selected). */
    fun totalOccurrences(draws: List<Draw>, totoType: TotoType): Map<Int, Int> {
        val counts = (1..totoType.totalNumbers).associateWith { 0 }.toMutableMap()
        draws.forEach { draw -> draw.numbers.forEach { n -> counts[n] = (counts[n] ?: 0) + 1 } }
        return counts
    }

    /**
     * Average occurrences-per-year for each number, over the distinct years
     * actually present in [draws]. Dividing by the number of years (rather
     * than using the raw total) keeps this comparable regardless of how
     * many years yearFilter happens to select.
     */
    fun averageOccurrencesPerYear(draws: List<Draw>, totoType: TotoType): Map<Int, Double> {
        val numberOfYears = draws.map { it.year }.distinct().size.coerceAtLeast(1)
        val totals = totalOccurrences(draws, totoType)
        return totals.mapValues { (_, total) -> total.toDouble() / numberOfYears }
    }

    /** The single overall average occurrences-per-year, across all numbers
     *  in the pool. This is the threshold the occurrence rule compares
     *  each candidate number's own average against. */
    fun overallAverageOccurrencesPerYear(draws: List<Draw>, totoType: TotoType): Double {
        val perNumber = averageOccurrencesPerYear(draws, totoType)
        return perNumber.values.sum() / totoType.totalNumbers
    }
}

/**
 * The occurrence rule: a candidate number passes only if its own average
 * occurrences-per-year is at or below [overallAveragePerYear] - i.e. it's
 * been drawn no more often, per year, than the typical number has.
 * Numbers that run "hot" relative to the field are discarded.
 */
private fun passesOccurrenceRule(
    number: Int,
    averageOccurrencesPerYear: Map<Int, Double>?,
    overallAveragePerYear: Double
): Boolean =
    averageOccurrencesPerYear == null || (averageOccurrencesPerYear[number] ?: 0.0) <= overallAveragePerYear

// =====================================================================
// Approach 1: dynamic top-N via cumulative coverage
// =====================================================================

object TopNSelector {

    /**
     * Returns the smallest prefix of [freq] (expected sorted descending by
     * count, as frequencyTable already returns it) whose cumulative share of
     * [totalDraws] reaches [coverage] (e.g. 0.75 = top patterns covering 75%
     * of historical draws). N is derived from the data + coverage target,
     * never hardcoded, and will differ per category and per dataset.
     */
    fun <T> selectByCoverage(freq: Map<T, Int>, totalDraws: Int, coverage: Double): List<Pair<T, Int>> {
        require(coverage in 0.0..1.0) { "coverage must be between 0 and 1" }
        require(totalDraws > 0) { "totalDraws must be positive" }
        val result = mutableListOf<Pair<T, Int>>()
        var cumulative = 0
        for ((pattern, count) in freq) {
            result.add(pattern to count)
            cumulative += count
            if (cumulative.toDouble() / totalDraws >= coverage) break
        }
        return result
    }
}

/**
 * Combines one sampled Low/High pattern, one sampled Odd/Even pattern and
 * one sampled Group pattern - each weighted-sampled from that category's
 * top-N list - into a concrete, internally consistent set of numbers.
 *
 * This is a mechanical constraint combiner, not a predictor: it does not
 * claim the resulting numbers are more likely to be drawn than any other
 * combination. It exists purely to turn "top-N patterns per category" into
 * an actual pick, honoring the structural constraint that a number's
 * Low/High, Odd/Even and Group label must all agree with the chosen
 * patterns at the same sorted position, plus the occurrence rule if supplied.
 */
class ConstrainedPredictionGenerator(
    private val totoType: TotoType,
    private val lowHighTopN: List<Pair<List<Int>, Int>>,
    private val oddEvenTopN: List<Pair<List<Int>, Int>>,
    private val groupTopN: List<Pair<List<Int>, Int>>,
    private val averageOccurrencesPerYear: Map<Int, Double>? = null,
    private val overallAveragePerYear: Double = 0.0,
    private val previousDrawNumbers: Set<Int> = emptySet(),
    private val random: Random = Random.Default
) {

    private fun <T> weightedSample(items: List<Pair<T, Int>>): T {
        val totalWeight = items.sumOf { it.second }
        var r = random.nextInt(totalWeight)
        for ((item, weight) in items) {
            if (r < weight) return item
            r -= weight
        }
        return items.last().first
    }

    /**
     * Builds numbers in ascending order position-by-position, so the
     * position in the pattern always matches the position in the final
     * sorted draw (no post-hoc re-sort, which would break the alignment).
     * Retries internally if a dead end is hit; returns null if no valid
     * combination of numbers satisfies all three patterns (plus the
     * occurrence rule) together.
     */
    private fun tryGenerateOnce(
        lowHighPattern: List<Int>,
        oddEvenPattern: List<Int>,
        groupPattern: List<Int>,
        maxAttempts: Int = 200
    ): IntArray? {
        val size = totoType.size
        repeat(maxAttempts) {
            val chosen = mutableListOf<Int>()
            var prev = 0
            var failed = false
            for (pos in 0 until size) {
                val candidates = ((prev + 1)..totoType.totalNumbers).filter { n ->
                    PatternAnalyzer.classifyLowHigh(n, totoType) == lowHighPattern[pos] &&
                            PatternAnalyzer.classifyOddEven(n) == oddEvenPattern[pos] &&
                            PatternAnalyzer.classifyGroup(n) == groupPattern[pos] &&
                            passesOccurrenceRule(n, averageOccurrencesPerYear, overallAveragePerYear) &&
                            n !in previousDrawNumbers
                }
                if (candidates.isEmpty()) {
                    failed = true
                    break
                }
                val pick = candidates[random.nextInt(candidates.size)]
                chosen.add(pick)
                prev = pick
            }
            if (!failed) return chosen.toIntArray()
        }
        return null
    }

    /**
     * Resamples new patterns up to [maxPatternResamples] times if a given
     * combination of patterns turns out to be structurally infeasible, or
     * if the result lands in [excludedDraws]. Returns null if no feasible,
     * non-excluded combination was found at all.
     */
    fun generate(excludedDraws: Set<List<Int>> = emptySet(), maxPatternResamples: Int = 50): IntArray? {
        repeat(maxPatternResamples) {
            val lh = weightedSample(lowHighTopN)
            val oe = weightedSample(oddEvenTopN)
            val gr = weightedSample(groupTopN)
            val result = tryGenerateOnce(lh, oe, gr)
            if (result != null && result.toList() !in excludedDraws) return result
        }
        return null
    }

    /** Generates up to [n] picks, skipping any that fall in [excludedDraws].
     *  May return fewer than [n] if feasible, non-excluded combinations run out. */
    fun generateMultiple(n: Int, excludedDraws: Set<List<Int>> = emptySet()): List<IntArray> {
        val picks = mutableListOf<IntArray>()
        repeat(n) { generate(excludedDraws)?.let { picks.add(it) } }
        return picks
    }
}

/**
 * Coarse counterpart to [ConstrainedPredictionGenerator]. The coarse Odd/Even
 * and Group states only carry totals (e.g. "3 evens", "4 distinct groups
 * hit"), not per-position labels, so they can't drive the ascending
 * per-position build the way Approach 1 does. Instead this builds numbers
 * respecting the FINE Low/High pattern per position (reliable, only 7
 * states), then rejects candidates whose overall even-count or group-spread
 * doesn't match the coarse targets, plus the occurrence rule if supplied.
 */
class CoarsePredictionGenerator(
    private val totoType: TotoType,
    private val averageOccurrencesPerYear: Map<Int, Double>? = null,
    private val overallAveragePerYear: Double = 0.0,
    private val previousDrawNumbers: Set<Int> = emptySet(),
    private val random: Random = Random.Default
) {
    private fun tryGenerateOnce(
        lowHighPattern: List<Int>,
        targetEvenCount: Int,
        targetGroupSpread: Int,
        excludedDraws: Set<List<Int>> = emptySet(),
        maxAttempts: Int = 2000
    ): IntArray? {
        val size = totoType.size
        repeat(maxAttempts) {
            val chosen = mutableListOf<Int>()
            var prev = 0
            var failed = false
            for (pos in 0 until size) {
                val candidates = ((prev + 1)..totoType.totalNumbers).filter { n ->
                    PatternAnalyzer.classifyLowHigh(n, totoType) == lowHighPattern[pos] &&
                            passesOccurrenceRule(n, averageOccurrencesPerYear, overallAveragePerYear) &&
                            n !in previousDrawNumbers
                }
                if (candidates.isEmpty()) {
                    failed = true
                    break
                }
                val pick = candidates[random.nextInt(candidates.size)]
                chosen.add(pick)
                prev = pick
            }
            if (failed) return@repeat
            val evens = chosen.count { it % 2 == 0 }
            val distinctGroups = chosen.map { PatternAnalyzer.classifyGroup(it) }.toSet().size
            if (evens == targetEvenCount && distinctGroups == targetGroupSpread && chosen !in excludedDraws) {
                return chosen.toIntArray()
            }
        }
        return null
    }

    fun generateMultiple(
        lowHighPattern: List<Int>,
        targetEvenCount: Int,
        targetGroupSpread: Int,
        n: Int,
        excludedDraws: Set<List<Int>> = emptySet()
    ): List<IntArray> {
        val picks = mutableListOf<IntArray>()
        repeat(n) {
            tryGenerateOnce(lowHighPattern, targetEvenCount, targetGroupSpread, excludedDraws)?.let { picks.add(it) }
        }
        return picks
    }
}

// =====================================================================
// Approach 2: Markov chains + chi-square independence test
// =====================================================================

data class ChiSquareResult(
    val chiSquare: Double,
    val degreesOfFreedom: Int,
    val pValue: Double,
    val statesAfterPooling: Int
) {
    val isSignificant: Boolean get() = pValue < 0.05

    override fun toString(): String =
        "chi2=${"%.3f".format(chiSquare)}, df=$degreesOfFreedom, p=${"%.4f".format(pValue)}, " +
                "states(after pooling)=$statesAfterPooling -> " +
                if (isSignificant) "SIGNIFICANT at 0.05 (possible dependence on previous draw)"
                else "not significant at 0.05 (consistent with independence / no memory)"
}

class MarkovChainAnalyzer<T>(orderedStates: List<T>) {

    val transitionCounts: Map<T, Map<T, Int>> = buildTransitionCounts(orderedStates)

    private fun buildTransitionCounts(states: List<T>): Map<T, Map<T, Int>> {
        val counts = mutableMapOf<T, MutableMap<T, Int>>()
        for (i in 0 until states.size - 1) {
            val from = states[i]
            val to = states[i + 1]
            val row = counts.getOrPut(from) { mutableMapOf() }
            row[to] = (row[to] ?: 0) + 1
        }
        return counts
    }

    /** Row-normalized P(next state | current state), most likely first. */
    fun predictNext(current: T): List<Pair<T, Double>> {
        val row = transitionCounts[current] ?: return emptyList()
        val total = row.values.sum()
        return row.entries
            .map { it.key to it.value.toDouble() / total }
            .sortedByDescending { it.second }
    }

    /**
     * Chi-square test of independence between consecutive states. States
     * seen fewer than [minStateCount] times (as either a "from" or "to"
     * state) are pooled into a single OTHER bucket on that axis, so the
     * test doesn't fall apart on cells with near-zero expected counts.
     */
    fun independenceTest(minStateCount: Int = 5): ChiSquareResult {
        val fromTotals = transitionCounts.mapValues { it.value.values.sum() }
        val allToStates = transitionCounts.values.flatMap { it.keys }.toSet()
        val toTotals = allToStates.associateWith { to ->
            transitionCounts.values.sumOf { it[to] ?: 0 }
        }

        fun <K> poolKey(key: K, totals: Map<K, Int>): String =
            if ((totals[key] ?: 0) >= minStateCount) key.toString() else "OTHER"

        val pooled = mutableMapOf<String, MutableMap<String, Int>>()
        for ((from, row) in transitionCounts) {
            val fromKey = poolKey(from, fromTotals)
            val target = pooled.getOrPut(fromKey) { mutableMapOf() }
            for ((to, count) in row) {
                val toKey = poolKey(to, toTotals)
                target[toKey] = (target[toKey] ?: 0) + count
            }
        }

        val fromKeys = pooled.keys.toList()
        val toKeys = pooled.values.flatMap { it.keys }.toSet().toList()
        val grandTotal = pooled.values.sumOf { row -> row.values.sum() }

        if (fromKeys.size < 2 || toKeys.size < 2 || grandTotal == 0) {
            return ChiSquareResult(0.0, 0, 1.0, fromKeys.size)
        }

        val rowTotals = fromKeys.associateWith { pooled[it]!!.values.sum() }
        val colTotals = toKeys.associateWith { col -> fromKeys.sumOf { pooled[it]!![col] ?: 0 } }

        var chiSquare = 0.0
        for (f in fromKeys) {
            for (t in toKeys) {
                val observed = (pooled[f]!![t] ?: 0).toDouble()
                val expected = rowTotals[f]!!.toDouble() * colTotals[t]!! / grandTotal
                if (expected > 0) {
                    chiSquare += (observed - expected).pow(2) / expected
                }
            }
        }

        val degreesOfFreedom = (fromKeys.size - 1) * (toKeys.size - 1)
        return ChiSquareResult(
            chiSquare = chiSquare,
            degreesOfFreedom = degreesOfFreedom,
            pValue = chiSquarePValue(chiSquare, degreesOfFreedom),
            statesAfterPooling = fromKeys.size
        )
    }
}

// ---------------------------------------------------------------------
// Chi-square p-value via the regularized incomplete gamma function
// (standard Numerical Recipes gammp/gammq implementation, self-contained
// so no external stats library is required).
// ---------------------------------------------------------------------

private fun logGamma(x: Double): Double {
    val cof = doubleArrayOf(
        76.18009172947146, -86.50532032941677, 24.01409824083091,
        -1.231739572450155, 0.1208650973866179e-2, -0.5395239384953e-5
    )
    var y = x
    var tmp = x + 5.5
    tmp -= (x + 0.5) * ln(tmp)
    var ser = 1.000000000190015
    for (j in cof.indices) {
        y += 1.0
        ser += cof[j] / y
    }
    return -tmp + ln(2.5066282746310005 * ser / x)
}

private fun gammaSeries(a: Double, x: Double): Double {
    if (x <= 0.0) return 0.0
    val itMax = 200
    val eps = 3.0e-9
    var ap = a
    var sum = 1.0 / a
    var del = sum
    for (i in 1..itMax) {
        ap += 1.0
        del *= x / ap
        sum += del
        if (abs(del) < abs(sum) * eps) break
    }
    return sum * exp(-x + a * ln(x) - logGamma(a))
}

private fun gammaContinuedFraction(a: Double, x: Double): Double {
    val itMax = 200
    val eps = 3.0e-9
    val fpMin = 1.0e-30
    var b = x + 1.0 - a
    var c = 1.0 / fpMin
    var d = 1.0 / b
    var h = d
    for (i in 1..itMax) {
        val an = -i * (i - a)
        b += 2.0
        d = an * d + b
        if (abs(d) < fpMin) d = fpMin
        c = b + an / c
        if (abs(c) < fpMin) c = fpMin
        d = 1.0 / d
        val del = d * c
        h *= del
        if (abs(del - 1.0) < eps) break
    }
    return exp(-x + a * ln(x) - logGamma(a)) * h
}

/** Regularized upper incomplete gamma Q(a, x) = 1 - P(a, x) */
private fun regularizedGammaQ(a: Double, x: Double): Double =
    if (x < a + 1.0) 1.0 - gammaSeries(a, x) else gammaContinuedFraction(a, x)

/** p-value = P(ChiSquare_df >= chiSquareStat) */
fun chiSquarePValue(chiSquareStat: Double, degreesOfFreedom: Int): Double {
    if (degreesOfFreedom <= 0 || chiSquareStat <= 0.0) return 1.0
    return regularizedGammaQ(degreesOfFreedom / 2.0, chiSquareStat / 2.0)
}

// =====================================================================
// Demo wiring
// =====================================================================

fun runApproach1(
    totoType: TotoType,
    draws: List<Draw>,
    numberOfPicks: Int,
    excludedDraws: Set<List<Int>> = emptySet(),
    coverage: Double = 0.75
) {
    val lowHighFreq = frequencyTable(draws) { PatternAnalyzer.lowHighPattern(it, totoType) }
    val oddEvenFreq = frequencyTable(draws) { PatternAnalyzer.oddEvenPattern(it) }
    val groupFreq = frequencyTable(draws) { PatternAnalyzer.groupPattern(it) }

    val lowHighTopN = TopNSelector.selectByCoverage(lowHighFreq, draws.size, coverage)
    val oddEvenTopN = TopNSelector.selectByCoverage(oddEvenFreq, draws.size, coverage)
    val groupTopN = TopNSelector.selectByCoverage(groupFreq, draws.size, coverage)

    val avgOccurrencesPerYear = NumberOccurrenceAnalyzer.averageOccurrencesPerYear(draws, totoType)
    val overallAvgPerYear = NumberOccurrenceAnalyzer.overallAverageOccurrencesPerYear(draws, totoType)
    val numbersPassingRule =
        (1..totoType.totalNumbers).count { (avgOccurrencesPerYear[it] ?: 0.0) <= overallAvgPerYear }

    val previousDrawNumbers = draws.sortedWith(compareBy({ it.year }, { it.id })).last().numbers.toSet()

    println("=== Approach 1: dynamic top-N @ ${(coverage * 100).toInt()}% coverage ===")
    println("Low/High: ${lowHighTopN.size} of ${lowHighFreq.size} patterns selected")
    println("Odd/Even: ${oddEvenTopN.size} of ${oddEvenFreq.size} patterns selected")
    println("Group:    ${groupTopN.size} of ${groupFreq.size} patterns selected")
    println(
        "Occurrence rule: overall average = ${"%.2f".format(overallAvgPerYear)} occurrences/year; " +
                "$numbersPassingRule of ${totoType.totalNumbers} numbers currently pass"
    )
    println("Previous-draw exclusion: ${previousDrawNumbers.joinToString(", ")}")

    val generator = ConstrainedPredictionGenerator(
        totoType, lowHighTopN, oddEvenTopN, groupTopN, avgOccurrencesPerYear, overallAvgPerYear, previousDrawNumbers
    )
    val picks = generator.generateMultiple(numberOfPicks, excludedDraws)
    println("Generated picks (valid, playable combinations - see note below):")
    picks.forEach { pick -> println(pick.joinToString(", ")) }
    if (picks.size < numberOfPicks) {
        println("  only ${picks.size} of $numberOfPicks requested picks could be generated (ran out of feasible pattern combinations)")
    }
    println("Note: these combine your most common historical patterns and are valid to play, but carry no higher odds than any other valid combination.")
}

fun runApproach2(
    totoType: TotoType,
    draws: List<Draw>,
    numberOfPicks: Int,
    excludedDraws: Set<List<Int>> = emptySet()
) {
    val sortedDraws = draws.sortedWith(compareBy({ it.year }, { it.id }))

    val lowHighStates = sortedDraws.map { PatternAnalyzer.lowHighPattern(it, totoType) }
    val oddEvenFineStates = sortedDraws.map { PatternAnalyzer.oddEvenPattern(it) }
    val groupFineStates = sortedDraws.map { PatternAnalyzer.groupPattern(it) }
    val oddEvenCoarseStates = sortedDraws.map { PatternAnalyzer.oddEvenCount(it) }
    val groupCoarseStates = sortedDraws.map { PatternAnalyzer.groupSpread(it) }

    val lowHighChain = MarkovChainAnalyzer(lowHighStates)
    val oddEvenFineChain = MarkovChainAnalyzer(oddEvenFineStates)
    val groupFineChain = MarkovChainAnalyzer(groupFineStates)
    val oddEvenCoarseChain = MarkovChainAnalyzer(oddEvenCoarseStates)
    val groupCoarseChain = MarkovChainAnalyzer(groupCoarseStates)

    val avgOccurrencesPerYear = NumberOccurrenceAnalyzer.averageOccurrencesPerYear(draws, totoType)
    val overallAvgPerYear = NumberOccurrenceAnalyzer.overallAverageOccurrencesPerYear(draws, totoType)
    val previousDrawNumbers = sortedDraws.last().numbers.toSet()

    println("\n=== Approach 2: Markov chains + independence tests ===")
    println("Occurrence rule: overall average = ${"%.2f".format(overallAvgPerYear)} occurrences/year")
    println("Previous-draw exclusion: ${previousDrawNumbers.joinToString(", ")}")
    println("Low/High (fine, 7 states):        ${lowHighChain.independenceTest()}")
    println("Odd/Even (fine, up to 64 states):  ${oddEvenFineChain.independenceTest()}")
    println("Odd/Even (coarse, count of evens): ${oddEvenCoarseChain.independenceTest()}")
    println("Group (fine, up to 210 states):    ${groupFineChain.independenceTest()}")
    println("Group (coarse, distinct groups):   ${groupCoarseChain.independenceTest()}")

    val lastDraw = sortedDraws.last()
    val lastLowHigh = PatternAnalyzer.lowHighPattern(lastDraw, totoType)
    val lastOddEvenFine = PatternAnalyzer.oddEvenPattern(lastDraw)
    val lastGroupFine = PatternAnalyzer.groupPattern(lastDraw)
    val lastOddEvenCoarse = PatternAnalyzer.oddEvenCount(lastDraw)
    val lastGroupCoarse = PatternAnalyzer.groupSpread(lastDraw)

    fun <T> printPrediction(label: String, chain: MarkovChainAnalyzer<T>, currentState: T) {
        val predictions = chain.predictNext(currentState)
        println("\nMost recent $label state: $currentState -> next-state probabilities:")
        if (predictions.isEmpty()) {
            println("  no observed transitions from this exact state in the historical data")
        } else {
            predictions.forEach { (state, prob) -> println("  $state -> ${"%.1f".format(prob * 100)}%") }
        }
    }

    printPrediction("Low/High", lowHighChain, lastLowHigh)
    printPrediction("Odd/Even (fine)", oddEvenFineChain, lastOddEvenFine)
    printPrediction("Odd/Even (coarse)", oddEvenCoarseChain, lastOddEvenCoarse)
    printPrediction("Group (fine)", groupFineChain, lastGroupFine)
    printPrediction("Group (coarse)", groupCoarseChain, lastGroupCoarse)

    // Turn the single most-likely next pattern per category into a concrete
    // number set, reusing the Approach 1 generator. Only the FINE-grained
    // chains carry positional information, so only those three can feed the
    // generator - the coarse chains (counts only) are diagnostic-only.
    val topLowHigh = lowHighChain.predictNext(lastLowHigh).firstOrNull()
    val topOddEven = oddEvenFineChain.predictNext(lastOddEvenFine).firstOrNull()
    val topGroup = groupFineChain.predictNext(lastGroupFine).firstOrNull()

    println("\n--- Picks from the FINE-grained chains' most-likely next pattern ---")
    if (topLowHigh == null || topOddEven == null || topGroup == null) {
        println("At least one category has never transitioned from its current exact state before in this dataset. No picks generated.")
    } else {
        println("NOTE: the Odd/Even and Group fine-grained chains are heavily data-sparse (see the independence test state/count figures above).")
        println("These picks mechanically combine the single most-observed transition per category - not a statistically grounded prediction.")
        val generator = ConstrainedPredictionGenerator(
            totoType,
            listOf(topLowHigh.first to 1),
            listOf(topOddEven.first to 1),
            listOf(topGroup.first to 1),
            avgOccurrencesPerYear,
            overallAvgPerYear,
            previousDrawNumbers
        )
        val picks = generator.generateMultiple(numberOfPicks, excludedDraws)
        picks.forEach { pick -> println(pick.joinToString(", ")) }
        if (picks.size < numberOfPicks) {
            println("  only ${picks.size} of $numberOfPicks requested picks could be generated")
        }
    }

    // Picks from the COARSE chains' most-likely next totals. These use the
    // reliable fine Low/High pattern for per-position structure, and the
    // coarse Odd/Even / Group predictions as overall totals to match via
    // rejection sampling (see CoarsePredictionGenerator).
    val topOddEvenCoarse = oddEvenCoarseChain.predictNext(lastOddEvenCoarse).firstOrNull()
    val topGroupCoarse = groupCoarseChain.predictNext(lastGroupCoarse).firstOrNull()

    println("\n--- Picks from the COARSE chains' most-likely next totals ---")
    if (topOddEvenCoarse == null || topGroupCoarse == null) {
        println("At least one coarse category has never transitioned from its current state before in this dataset. No picks generated.")
    } else {
        println("Target: Low/High = $lastLowHigh (next most likely), even-count = ${topOddEvenCoarse.first}, distinct groups hit = ${topGroupCoarse.first}")
        val coarseGenerator =
            CoarsePredictionGenerator(totoType, avgOccurrencesPerYear, overallAvgPerYear, previousDrawNumbers)
        val picks = coarseGenerator.generateMultiple(
            topLowHigh?.first ?: lastLowHigh,
            topOddEvenCoarse.first,
            topGroupCoarse.first,
            numberOfPicks,
            excludedDraws
        )
        picks.forEach { pick -> println(pick.joinToString(", ")) }
        if (picks.size < numberOfPicks) {
            println("  only ${picks.size} of $numberOfPicks requested picks could be generated (targets may be hard to satisfy jointly)")
        }
    }
}