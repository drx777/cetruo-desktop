package de.cetruo.desktop

import org.apache.pdfbox.Loader
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PdfContactSheetExporterTest {
    private fun card(name: String, width: Double = 180.0, height: Double = 252.0) =
        PdfContactSheetExporter.CardSpec(Paths.get(name), width, height)

    @Test
    fun emptyInputProducesNoPages() {
        assertTrue(PdfContactSheetExporter.planA4(emptyList()).isEmpty())
    }

    @Test
    fun slotsStayInsidePageBounds() {
        val pages = PdfContactSheetExporter.planA4(List(12) { card("card-$it.png") })
        assertTrue(pages.isNotEmpty())

        pages.forEach { page ->
            page.slots.forEach { slot ->
                assertTrue(slot.x >= 0.0)
                assertTrue(slot.y >= 0.0)
                assertTrue(slot.x + slot.widthPt <= page.pageSize.width + 0.001)
                assertTrue(slot.y + slot.heightPt <= page.pageSize.height + 0.001)
            }
        }
    }

    @Test
    fun cardDimensionsAreScaledConsistently() {
        val pages = PdfContactSheetExporter.planA4(listOf(card("one.png")), scale = 0.5)
        val slot = pages.single().slots.single()
        assertEquals(90.0, slot.widthPt, 0.001)
        assertEquals(126.0, slot.heightPt, 0.001)
    }

    @Test
    fun interleavedCardSizesKeepTheirOrderAndSharePages() {
        val cards = List(9) { index ->
            if (index == 1) card("card-$index.png", 252.0, 180.0) else card("card-$index.png")
        }

        val pages = PdfContactSheetExporter.planA4(cards, mixAspectRatios = true)

        assertEquals(listOf(7, 2), pages.map { it.slots.size })
        assertEquals(cards, pages.flatMap { page -> page.slots.map { it.card } })
        val (first, second) = pages.first().slots
        assertEquals(252.0, second.widthPt)
        assertEquals(180.0, second.heightPt)
        assertTrue(second.x > first.x + first.widthPt)
        assertEquals(first.y + first.heightPt, second.y + second.heightPt, 0.001)
    }

    @Test
    fun defaultPaginationGroupsMatchingAspectRatiosAndKeepsOrderWithinEachGroup() {
        val cards = listOf(
            card("first.png"),
            card("same-ratio-at-half-size.png", 90.0, 126.0),
            card("slightly-different-ratio.png", 180.0, 250.0),
            card("original-ratio-again.png")
        )

        val pages = PdfContactSheetExporter.planA4(cards)

        assertEquals(
            listOf(listOf(cards[0], cards[1], cards[3]), listOf(cards[2])),
            pages.map { page -> page.slots.map { it.card } }
        )
    }

    @Test
    fun singleCardPagesUseExactCardDimensionsWithoutMargins() {
        val first = PdfContactSheetExporter.CardSpec(Paths.get("first.png"), 180.0, 252.0)
        val second = PdfContactSheetExporter.CardSpec(Paths.get("second.png"), 200.0, 280.0)

        val pages = PdfContactSheetExporter.planSingleCardPages(listOf(first, second))

        assertEquals(2, pages.size)

        val firstPage = pages[0]
        assertEquals(180f, firstPage.pageSize.width)
        assertEquals(252f, firstPage.pageSize.height)
        assertEquals(1, firstPage.slots.size)
        assertEquals(0.0, firstPage.slots[0].x)
        assertEquals(0.0, firstPage.slots[0].y)
        assertEquals(180.0, firstPage.slots[0].widthPt)
        assertEquals(252.0, firstPage.slots[0].heightPt)

        val secondPage = pages[1]
        assertEquals(200f, secondPage.pageSize.width)
        assertEquals(280f, secondPage.pageSize.height)
        assertEquals(1, secondPage.slots.size)
        assertEquals(0.0, secondPage.slots[0].x)
        assertEquals(0.0, secondPage.slots[0].y)
        assertEquals(200.0, secondPage.slots[0].widthPt)
        assertEquals(280.0, secondPage.slots[0].heightPt)
    }

    @Test
    fun singleCardPagesReturnEmptyForNoCards() {
        assertTrue(PdfContactSheetExporter.planSingleCardPages(emptyList()).isEmpty())
    }

    @Test
    fun a4ScaleIsClampedToSupportedRange() {
        val tooSmall = PdfContactSheetExporter.planA4(listOf(card("small.png")), scale = 0.01)
            .single().slots.single()
        val tooLarge = PdfContactSheetExporter.planA4(listOf(card("large.png")), scale = 5.0)
            .single().slots.single()

        assertEquals(45.0, tooSmall.widthPt, 0.001)
        assertEquals(63.0, tooSmall.heightPt, 0.001)
        assertEquals(180.0, tooLarge.widthPt, 0.001)
        assertEquals(252.0, tooLarge.heightPt, 0.001)
    }

    @Test
    fun a4MarginAndGapAreClampedWithoutPushingSlotsOutsidePage() {
        val pages = PdfContactSheetExporter.planA4(
            cards = List(20) { card("card-$it.png") },
            marginMm = 999.0,
            gapMm = 999.0
        )

        assertTrue(pages.isNotEmpty())
        pages.forEach { page ->
            page.slots.forEach { slot ->
                assertTrue(slot.x >= 0.0)
                assertTrue(slot.y >= 0.0)
                assertTrue(slot.x + slot.widthPt <= page.pageSize.width + 0.001)
                assertTrue(slot.y + slot.heightPt <= page.pageSize.height + 0.001)
            }
        }
    }

    @Test
    fun plannerChoosesLandscapeWhenItFitsMoreCards() {
        val wide = card("wide.png", width = 300.0, height = 120.0)
        val page = PdfContactSheetExporter.planA4(List(4) { wide }).first()

        assertTrue(page.pageSize.width > page.pageSize.height)
    }

    @Test
    fun vectorPdfExportPreservesPlannedPageSizeWithoutRasterizingPureSvg() {
        val root = Files.createTempDirectory("cardforge-vector-pdf")
        val target = root.resolve("vector.pdf")
        val spec = card("vector.svg", width = 180.0, height = 252.0)
        val plans = PdfContactSheetExporter.planSingleCardPages(listOf(spec))

        PdfContactSheetExporter.exportVector(target, plans) {
            """
                <svg xmlns="http://www.w3.org/2000/svg" width="180" height="252" viewBox="0 0 180 252">
                  <rect x="5" y="5" width="170" height="242" rx="8" fill="#ffffff" stroke="#111111" stroke-width="2"/>
                  <text x="20" y="40" font-family="serif" font-size="18">Vector Card</text>
                </svg>
            """.trimIndent()
        }

        Loader.loadPDF(target.toFile()).use { document ->
            assertEquals(1, document.numberOfPages)
            val page = document.getPage(0)
            assertEquals(180f, page.mediaBox.width, 0.01f)
            assertEquals(252f, page.mediaBox.height, 0.01f)
            assertTrue(page.resources.xObjectNames.none(), "Pure SVG page should not contain raster/image XObjects")
        }
    }

    @Test
    fun vectorPdfPreservesExternalArtworkImageResource() {
        val root = Files.createTempDirectory("cardforge-vector-pdf-artwork")
        val target = root.resolve("vector-artwork.pdf")
        val artwork = root.resolve("artwork.png")
        val spec = card("vector.svg", width = 180.0, height = 252.0)
        val plans = PdfContactSheetExporter.planSingleCardPages(listOf(spec))
        val pixel = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAusB9Y9Z0iAAAAAASUVORK5CYII="
        )
        Files.write(artwork, pixel)
        val href = artwork.toUri().toString()

        PdfContactSheetExporter.exportVector(target, plans) {
            """
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     width="180" height="252" viewBox="0 0 180 252">
                  <image x="0" y="0" width="180" height="252"
                         href="$href"
                         xlink:href="$href"/>
                </svg>
            """.trimIndent()
        }

        Loader.loadPDF(target.toFile()).use { document ->
            assertEquals(1, document.numberOfPages)
            val page = document.getPage(0)
            assertTrue(page.resources.xObjectNames.any(), "Artwork should survive as a PDF image resource")
        }
    }
}
