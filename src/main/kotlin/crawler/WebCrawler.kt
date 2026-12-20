package crawler

import model.TotoType
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.select.Elements
import org.openqa.selenium.chrome.ChromeDriver
import org.openqa.selenium.chrome.ChromeOptions
import util.Constants.PAGE_URL_5x35
import util.Constants.PAGE_URL_6x42
import util.Constants.PAGE_URL_6x49
import util.Constants.PAGE_YEAR
import util.Constants.PATH_TXT_5x35
import util.Constants.PATH_TXT_6x42
import util.Constants.PATH_TXT_6x49
import util.IO
import util.Logger

class WebCrawler {

    private val cookies = mutableMapOf<String, String>()

    fun crawl(totoType: TotoType) {
        // Load past drawings
        val filePath: String = when (totoType) {
            TotoType.T_5X35 -> PATH_TXT_5x35 + PAGE_YEAR
            TotoType.T_6X42 -> PATH_TXT_6x42 + PAGE_YEAR
            TotoType.T_6X49 -> PATH_TXT_6x49 + PAGE_YEAR
        }
        val pastDrawings: List<String> = IO.getTxtFileContents(filePath)
        val contentBuilder = StringBuilder()
        pastDrawings.forEach { contentBuilder.appendLine(it) }
        var currentDrawing: Int = if (totoType == TotoType.T_5X35) {
            pastDrawings.size / 2
        } else {
            pastDrawings.size
        }
        /*
        if (currentDrawing == 0) {
            currentDrawing = 1
        } else {
            currentDrawing += 1
        }
        */
        Logger.p("INFO: Current drawings count for $totoType - $PAGE_YEAR - $currentDrawing")

        // Fetch new drawings from web
        val pageUrl: String = when (totoType) {
            TotoType.T_5X35 -> "$PAGE_URL_5x35$PAGE_YEAR-"
            TotoType.T_6X42 -> "$PAGE_URL_6x42$PAGE_YEAR-"
            TotoType.T_6X49 -> "$PAGE_URL_6x49$PAGE_YEAR-"
        }
        var saveToFile = false
        do {
            val document: Document? = readPage(pageUrl + currentDrawing)

            if (document == null) {
                Logger.p("ERROR! HTML Document is empty")
                break
            }

            // Gets the individual numbers as a list of elements
            // Alternative css query: "span[class*=ball-white]"
            val numbers: Elements =
                document.select("div.tir_numbers > div.row > div.col-sm-6.text-right.nopadding > span.ball-white")
            if (numbers.isEmpty()) {
                Logger.p("ERROR! Didn't select any elements")
                break
            }

            if (totoType == TotoType.T_5X35) {
                val drawingsCount = numbers.size / 5
                val drawings = mutableListOf<Elements>()
                for (i in 0 until drawingsCount) {
                    drawings.add(Elements(numbers.slice(i * 5..i * 5 + 4)))
                }
                drawings.forEach { drawing ->
                    contentBuilder.appendLine(drawing.text().replace(" ", ","))
                }
            } else {
                val drawing = numbers.text().replace(" ", ",")
                contentBuilder.appendLine(drawing)
            }

            if (saveToFile.not()) {
                saveToFile = true
            }

            currentDrawing += 1
        } while (true)

        if (saveToFile) {
            Logger.p("INFO: Saving new drawings...")
            IO.saveTxtFile(filePath, contentBuilder.toString())
            return
        }

        Logger.p("INFO: No new drawings were added")
    }

    private fun readPage(url: String): Document? {
        val options = ChromeOptions().apply {
            //addArguments("--headless=new")
            addArguments("--window-size=1920,1080")
        }

        val driver = ChromeDriver(options)

        try {
            driver.manage().timeouts().pageLoadTimeout(
                java.time.Duration.ofSeconds(30)
            )

            driver.get(url)

            val wait = org.openqa.selenium.support.ui.WebDriverWait(
                driver,
                java.time.Duration.ofSeconds(20)
            )

            // Wait for the document to finish loading.
            wait.until {
                (driver as org.openqa.selenium.JavascriptExecutor)
                    .executeScript("return document.readyState") == "complete"
            }

            // Check whether the expected lottery results are present.
            val selector =
                "div.tir_numbers > div.row > " +
                        "div.col-sm-6.text-right.nopadding > span.ball-white"

            // Allow time for dynamically rendered content.
            try {
                wait.until {
                    driver.findElements(
                        org.openqa.selenium.By.cssSelector(selector)
                    ).isNotEmpty()
                }
            } catch (e: org.openqa.selenium.TimeoutException) {
                val pageTitle = driver.title
                val pageSource = driver.pageSource

                Logger.p("ERROR! Expected lottery numbers were not found.")
                Logger.p("Page title: $pageTitle")
                Logger.p("URL: ${driver.currentUrl}")

                // Do not mistake a CAPTCHA page for a valid result.
                if (
                    pageSource.contains("captcha", ignoreCase = true) ||
                    pageSource.contains("reese84", ignoreCase = true)
                ) {
                    Logger.p("ERROR! CAPTCHA / bot protection detected.")
                }

                return null
            }

            val html = driver.pageSource

            Logger.p("SUCCESS! Received web page at $url")

            return Jsoup.parse(html)

        } catch (e: Exception) {
            Logger.p("ERROR! Failed getting the page body at $url")
            Logger.p(e.message ?: "Unknown error")

            return null

        } finally {
            driver.quit()
        }
    }
}