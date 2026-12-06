package systems.vibecode2

import model.Draw
import model.TotoType
import model.loadDrawings

fun vibeCodeRun2(totoType: TotoType, yearFilter: Int, numberOfPicks: Int) {
    val allDraws = loadDrawings(totoType)
    val draws = filterByYears(allDraws, yearFilter)

    /*
    val lowHighFreq = frequencyTable(draws) { PatternAnalyzer.lowHighPattern(it, totoType) }
    val oddEvenFreq = frequencyTable(draws) { PatternAnalyzer.oddEvenPattern(it) }
    val groupFreq = frequencyTable(draws) { PatternAnalyzer.groupPattern(it) }
    println("Total draws analyzed: ${draws.size}")
    println("\n=== Low/High patterns (0=Low, 1=High), ${lowHighFreq.size} distinct patterns ===")
    lowHighFreq.forEach { (pattern, count) -> println("$pattern -> $count") }
    println("\n=== Odd/Even patterns (0=Odd, 1=Even), ${oddEvenFreq.size} distinct patterns ===")
    oddEvenFreq.forEach { (pattern, count) -> println("$pattern -> $count") }
    println("\n=== Group patterns (decade index per number), ${groupFreq.size} distinct patterns ===")
    groupFreq.forEach { (pattern, count) -> println("$pattern -> $count") }
    */

    val excludedDraws: Set<List<Int>> = when (totoType) {
        TotoType.T_6X49 -> allDraws.map { it.numbers.sorted() }.toSet()
        TotoType.T_6X42 -> emptySet()
        TotoType.T_5X35 -> emptySet()
    }
    runApproach1(totoType, draws, numberOfPicks, excludedDraws)
    runApproach2(totoType, draws, numberOfPicks, excludedDraws)
}

// ---------------------------------------------------------------------
// Year filtering
// ---------------------------------------------------------------------

/** Keep only draws whose year is above the provided filter. */
fun filterByYears(draws: List<Draw>, year: Int): List<Draw> =
    draws.filter { it.year >= year }

/** Keep only draws within [startYear, endYear] inclusive. */
fun filterByYearRange(draws: List<Draw>, startYear: Int, endYear: Int): List<Draw> =
    draws.filter { it.year in startYear..endYear }

// ---------------------------------------------------------------------
// Classification
// ---------------------------------------------------------------------

object PatternAnalyzer {

    /** Midpoint of the number pool for a given toto type. */
    private fun middle(totoType: TotoType): Double = totoType.totalNumbers / 2.0

    /** 0 = LOW (<= middle), 1 = HIGH (> middle) */
    fun classifyLowHigh(number: Int, totoType: TotoType): Int =
        if (number <= middle(totoType)) 0 else 1

    /** 0 = ODD, 1 = EVEN */
    fun classifyOddEven(number: Int): Int =
        if (number % 2 == 0) 1 else 0

    /**
     * Decade-based group index: 0 -> 0-9, 1 -> 10-19, 2 -> 20-29, ...
     * Generalizes to any pool size without per-type hardcoding:
     *   6x49 -> groups 0..4 (0-9,10-19,20-29,30-39,40-49)
     *   6x42 -> groups 0..4 (0-9,10-19,20-29,30-39,40-42)
     *   5x35 -> groups 0..3 (0-9,10-19,20-29,30-35)
     */
    fun classifyGroup(number: Int): Int = number / 10

    /** How many distinct groups exist for a given toto type. */
    fun groupCount(totoType: TotoType): Int = (totoType.totalNumbers / 10) + 1

    /**
     * Returns the Low/High pattern for a draw as a list, one entry per
     * drawn number, in ascending numeric order (so the pattern is
     * positionally comparable across draws).
     */
    fun lowHighPattern(draw: Draw, totoType: TotoType): List<Int> =
        draw.numbers.sorted().map { classifyLowHigh(it, totoType) }

    fun oddEvenPattern(draw: Draw): List<Int> =
        draw.numbers.sorted().map { classifyOddEven(it) }

    fun groupPattern(draw: Draw): List<Int> =
        draw.numbers.sorted().map { classifyGroup(it) }
}

// ---------------------------------------------------------------------
// Frequency tables
// ---------------------------------------------------------------------

/**
 * Generic frequency table builder: counts how many draws produced each
 * distinct pattern, sorted from most to least frequent.
 */
fun <T> frequencyTable(draws: List<Draw>, patternOf: (Draw) -> T): Map<T, Int> {
    val freq = mutableMapOf<T, Int>()
    draws.forEach { draw ->
        val pattern = patternOf(draw)
        freq[pattern] = (freq[pattern] ?: 0) + 1
    }
    // sort by descending count for readability
    return freq.entries
        .sortedByDescending { it.value }
        .associate { it.key to it.value }
}