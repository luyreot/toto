import crawler.WebCrawler
import model.TotoType
import systems.correlations.model.Drawings
import systems.correlations.predictViaNumberDistributionPerPosition
import systems.deeplearning.generateCombinations
import systems.deeplearning.predictNumbers
import systems.deeplearning.trainNetwork
import systems.noname.generate
import systems.vibecode.vibeCodeRun
import systems.vibecode2.vibeCodeRun2
import util.*
import visualizer.NumberViewer
import javax.swing.SwingUtilities

object Main {

    @JvmStatic
    fun main(args: Array<String>) {
        Logger.p("=== MAIN START ===")

        if (webCrawl) {
            WebCrawler().apply {
                crawl(TotoType.T_5X35)
                crawl(TotoType.T_6X42)
                crawl(TotoType.T_6X49)
            }
        }

        val predictionsSize: Int = when (totoType) {
            TotoType.T_6X49 -> 4
            TotoType.T_6X42 -> 4
            TotoType.T_5X35 -> 4
        }

        if (numberCorrelations) {
            val allDrawings = Drawings(totoType, 2016)
//            allDataClasses(totoType)
            predictViaNumberDistributionPerPosition(totoType, allDrawings, predictionsSize)
            return
        }

        if (vibeCode) {
            totoTypes.forEach {
                println("Toto Type - ${it.name}")
                vibeCodeRun(
                    it,
                    yearFilter = 2018,
                    printTicketsCount = predictionsSize,
                    generateTicketsFromPool = false
                )
                println()
            }
            return
        }

        if (vibeCode2) {
            totoTypes.forEach {
                println("Toto Type - ${it.name}")
                vibeCodeRun2(
                    totoType = it,
                    yearFilter = 2018,
                    numberOfPicks = predictionsSize
                )
                println()
            }
        }

        if (deepLearning) {
            trainNetwork(totoType)
//            analyzeNetwork(totoType)

            val predictedNumbers = predictNumbers(totoType)

            generateCombinations(totoType.size, predictedNumbers, predictionsSize)

            if (showUiPicker) {
                SwingUtilities.invokeLater {
                    NumberViewer(totoType, predictedNumbers, totoType.size, 1)
                }
            }
            return
        }

        if (noName) {
            generate(totoType, 4)
            return
        }

        Logger.p("=== MAIN END ===")
    }
}