package de.cetruo.desktop

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.multipdf.PDFMergerUtility
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.batik.transcoder.TranscoderInput
import org.apache.batik.transcoder.TranscoderOutput
import org.apache.fop.svg.PDFTranscoder
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.nio.file.Path
import kotlin.math.floor
import kotlin.math.round

object PdfContactSheetExporter {
    data class CardSpec(val path: Path, val widthPt: Double, val heightPt: Double)
    data class Slot(
        val card: CardSpec,
        val x: Double,
        val y: Double,
        val widthPt: Double,
        val heightPt: Double
    )
    data class PagePlan(val slots: List<Slot>, val pageSize: PDRectangle)

    private const val DEFAULT_MARGIN_MM = 10.0
    private const val DEFAULT_GAP_MM = 3.0
    private const val PT_PER_MM = 72.0 / 25.4
    private const val ASPECT_RATIO_PRECISION = 1_000_000.0

    fun planSingleCardPages(cards: List<CardSpec>): List<PagePlan> =
        cards.map { card ->
            val page = PDRectangle(card.widthPt.toFloat(), card.heightPt.toFloat())
            PagePlan(
                slots = listOf(
                    Slot(
                        card = card,
                        x = 0.0,
                        y = 0.0,
                        widthPt = card.widthPt,
                        heightPt = card.heightPt
                    )
                ),
                pageSize = page
            )
        }

    fun planA4(
        cards: List<CardSpec>,
        scale: Double = 1.0,
        marginMm: Double = DEFAULT_MARGIN_MM,
        gapMm: Double = DEFAULT_GAP_MM,
        mixAspectRatios: Boolean = false
    ): List<PagePlan> {
        if (cards.isEmpty()) return emptyList()
        val safeScale = scale.coerceIn(0.25, 1.0)
        val marginPt = marginMm.coerceIn(0.0, 30.0) * PT_PER_MM
        val gapPt = gapMm.coerceIn(0.0, 15.0) * PT_PER_MM

        val portrait = PDRectangle.A4
        val landscape = PDRectangle(portrait.height, portrait.width)

        fun uniformCapacity(page: PDRectangle, card: CardSpec): Int {
            val availableW = page.width - 2 * marginPt
            val availableH = page.height - 2 * marginPt
            val columns = floor((availableW + gapPt) / (card.widthPt * safeScale + gapPt)).toInt()
            val rows = floor((availableH + gapPt) / (card.heightPt * safeScale + gapPt)).toInt()
            return columns * rows
        }

        fun packPage(page: PDRectangle, group: List<CardSpec>, startIndex: Int): PagePlan {
            val slots = mutableListOf<Slot>()
            var x = marginPt
            var rowTop = page.height - marginPt
            var rowHeight = 0.0
            for (index in startIndex until group.size) {
                val card = group[index]
                val width = card.widthPt * safeScale
                val height = card.heightPt * safeScale
                if (rowHeight > 0.0 &&
                    (x + width > page.width - marginPt || rowTop - height < marginPt)
                ) {
                    x = marginPt
                    rowTop -= rowHeight + gapPt
                    rowHeight = 0.0
                }
                if (x + width > page.width - marginPt || rowTop - height < marginPt) break

                slots.add(Slot(card, x, rowTop - height, width, height))
                x += width + gapPt
                rowHeight = maxOf(rowHeight, height)
            }
            return PagePlan(slots, page)
        }

        fun planPage(group: List<CardSpec>, startIndex: Int): PagePlan {
            val portraitPlan = packPage(portrait, group, startIndex)
            val landscapePlan = packPage(landscape, group, startIndex)
            val first = group[startIndex]
            val page = when {
                landscapePlan.slots.size > portraitPlan.slots.size -> landscapePlan
                portraitPlan.slots.size > landscapePlan.slots.size -> portraitPlan
                uniformCapacity(landscape, first) > uniformCapacity(portrait, first) -> landscapePlan
                else -> portraitPlan
            }

            // Preserve the requested scale for a card that cannot fit on either A4 orientation.
            return page.takeIf { it.slots.isNotEmpty() } ?: PagePlan(
                slots = listOf(
                    Slot(
                        card = first,
                        x = marginPt,
                        y = page.pageSize.height - marginPt - first.heightPt * safeScale,
                        widthPt = first.widthPt * safeScale,
                        heightPt = first.heightPt * safeScale
                    )
                ),
                pageSize = page.pageSize
            )
        }

        val groups = if (mixAspectRatios) listOf(cards) else cards.groupBy { card ->
            round(card.widthPt / card.heightPt * ASPECT_RATIO_PRECISION)
        }.values
        return buildList {
            for (group in groups) {
                var nextIndex = 0
                while (nextIndex < group.size) {
                    val plan = planPage(group, nextIndex)
                    add(plan)
                    nextIndex += plan.slots.size
                }
            }
        }
    }

    private data class SvgBody(val viewBox: String, val inner: String)

    private fun svgBody(svg: String): SvgBody {
        val start = svg.indexOf("<svg")
        require(start >= 0) { "Card SVG has no <svg> root" }
        val openEnd = svg.indexOf('>', start)
        val close = svg.lastIndexOf("</svg>")
        require(openEnd > start && close > openEnd) { "Card SVG root is incomplete" }
        val opening = svg.substring(start, openEnd + 1)
        val viewBox = Regex("""viewBox\s*=\s*["\']([^"\']+)["\']""", RegexOption.IGNORE_CASE)
            .find(opening)?.groupValues?.getOrNull(1)
            ?: error("Card SVG is missing viewBox")
        return SvgBody(viewBox, svg.substring(openEnd + 1, close))
    }

    private fun scopedSvgBody(body: String, prefix: String): String {
        val ids = Regex("""\bid=["\']([^"\']+)["\']""").findAll(body)
            .map { it.groupValues[1] }
            .toSet()
        var scoped = body
        ids.forEach { id ->
            val replacement = "${prefix}-${id}"
            scoped = scoped
                .replace("id=\"${id}\"", "id=\"${replacement}\"")
                .replace("id='${id}'", "id='${replacement}'")
                .replace("url(#${id})", "url(#${replacement})")
                .replace("href=\"#${id}\"", "href=\"#${replacement}\"")
                .replace("href='#${id}'", "href='#${replacement}'")
                .replace("xlink:href=\"#${id}\"", "xlink:href=\"#${replacement}\"")
                .replace("xlink:href='#${id}'", "xlink:href='#${replacement}'")
        }
        return scoped
    }

    private fun vectorPageSvg(plan: PagePlan, renderSvg: (Path) -> String): String {
        val pageW = plan.pageSize.width.toDouble()
        val pageH = plan.pageSize.height.toDouble()
        val cards = plan.slots.mapIndexed { index, slot ->
            val parsed = svgBody(renderSvg(slot.card.path))
            val inner = scopedSvgBody(parsed.inner, "card${index}")
            val yFromTop = pageH - slot.y - slot.heightPt
            """
                <svg x="${slot.x}" y="${yFromTop}" width="${slot.widthPt}" height="${slot.heightPt}"
                     viewBox="${parsed.viewBox}" preserveAspectRatio="none">
                  ${inner}
                </svg>
            """.trimIndent()
        }.joinToString("\n")

        return """
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                 width="${pageW}pt" height="${pageH}pt" viewBox="0 0 ${pageW} ${pageH}">
              ${cards}
            </svg>
        """.trimIndent()
    }

    fun exportVector(target: Path, pages: List<PagePlan>, renderSvg: (Path) -> String) {
        PDDocument().use { document ->
            pages.forEach { plan ->
                val pageSvg = vectorPageSvg(plan, renderSvg)
                val pdfBytes = ByteArrayOutputStream().use { output ->
                    val input = TranscoderInput(StringReader(pageSvg)).apply {
                        // FOP/Batik applies same-origin checks to external resources. The generated
                        // page SVG lives in memory, so give it a real document URL rooted beside
                        // the card source files; otherwise file: artwork references are rejected.
                        uri = plan.slots.firstOrNull()?.card?.path
                            ?.toAbsolutePath()?.normalize()?.parent
                            ?.toUri()?.toString()
                    }
                    PDFTranscoder().transcode(
                        input,
                        TranscoderOutput(output)
                    )
                    output.toByteArray()
                }
                Loader.loadPDF(pdfBytes).use { source ->
                    PDFMergerUtility().appendDocument(document, source)
                }
            }
            document.save(target.toFile())
        }
    }

    fun export(target: Path, pages: List<PagePlan>, renderPng: (Path) -> ByteArray) {
        PDDocument().use { document ->
            pages.forEach { plan ->
                val page = PDPage(plan.pageSize)
                document.addPage(page)
                PDPageContentStream(document, page).use { content ->
                    plan.slots.forEach { slot ->
                        val png = renderPng(slot.card.path)
                        val image = PDImageXObject.createFromByteArray(document, png, slot.card.path.fileName.toString())
                        content.drawImage(
                            image,
                            slot.x.toFloat(),
                            slot.y.toFloat(),
                            slot.widthPt.toFloat(),
                            slot.heightPt.toFloat()
                        )
                    }
                }
            }
            document.save(target.toFile())
        }
    }
}
