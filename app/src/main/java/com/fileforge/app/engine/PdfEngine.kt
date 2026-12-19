package com.fileforge.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import java.io.ByteArrayOutputStream
import java.io.IOException

object PdfEngine {
    private fun init(context: Context) {
        PDFBoxResourceLoader.init(context.applicationContext)
    }

    fun imagesToPdf(context: Context, images: List<Uri>, output: Uri) {
        require(images.isNotEmpty()) { "Select at least one image." }
        init(context)
        PDDocument().use { document ->
            images.forEach { uri ->
                val bitmap = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it)
                } ?: throw IOException("Could not read an image.")
                try {
                    val page = PDPage(PDRectangle.A4)
                    document.addPage(page)
                    val pdImage = LosslessFactory.createFromImage(document, bitmap)
                    val pageWidth = page.mediaBox.width
                    val pageHeight = page.mediaBox.height
                    val scale = minOf(pageWidth / pdImage.width, pageHeight / pdImage.height)
                    val drawWidth = pdImage.width * scale
                    val drawHeight = pdImage.height * scale
                    val x = (pageWidth - drawWidth) / 2f
                    val y = (pageHeight - drawHeight) / 2f
                    PDPageContentStream(document, page).use { stream ->
                        stream.drawImage(pdImage, x, y, drawWidth, drawHeight)
                    }
                } finally {
                    bitmap.recycle()
                }
            }
            context.contentResolver.openOutputStream(output, "w")?.use { document.save(it) }
                ?: throw IOException("Could not create the PDF output.")
        }
    }

    fun merge(context: Context, inputs: List<Uri>, output: Uri) {
        require(inputs.size >= 2) { "Select at least two PDF files." }
        init(context)
        val merger = PDFMergerUtility()
        inputs.forEach { uri ->
            val stream = context.contentResolver.openInputStream(uri)
                ?: throw IOException("Could not open one of the PDF files.")
            merger.addSource(stream)
        }
        val out = context.contentResolver.openOutputStream(output, "w")
            ?: throw IOException("Could not create the merged PDF.")
        out.use { merger.destinationStream = it; merger.mergeDocuments() }
    }

    fun rotateAllPages(context: Context, input: Uri, output: Uri, degrees: Int = 90) {
        init(context)
        val stream = context.contentResolver.openInputStream(input)
            ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { document ->
            for (page in document.pages) page.rotation = (page.rotation + degrees) % 360
            context.contentResolver.openOutputStream(output, "w")?.use { document.save(it) }
                ?: throw IOException("Could not create the rotated PDF.")
        }
    }

    fun splitIntoPages(context: Context, input: Uri, folderTree: Uri) {
        init(context)
        val stream = context.contentResolver.openInputStream(input)
            ?: throw IOException("Could not open the PDF.")
        val root = DocumentFile.fromTreeUri(context, folderTree)
            ?: throw IOException("Could not access the selected folder.")
        PDDocument.load(stream).use { source ->
            require(source.numberOfPages > 0) { "The PDF has no pages." }
            for (index in 0 until source.numberOfPages) {
                PDDocument().use { single ->
                    single.importPage(source.getPage(index))
                    val file = root.createFile("application/pdf", "FileForge_Page_${index + 1}.pdf")
                        ?: throw IOException("Could not create output for page ${index + 1}.")
                    context.contentResolver.openOutputStream(file.uri, "w")?.use { single.save(it) }
                        ?: throw IOException("Could not write page ${index + 1}.")
                }
            }
        }
    }

    // Rewrites the PDF locally. This can remove some structural overhead, but size reduction
    // is document-dependent and is not guaranteed to shrink every PDF.
    fun optimize(context: Context, input: Uri, output: Uri) {
        init(context)
        val stream = context.contentResolver.openInputStream(input)
            ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { document ->
            context.contentResolver.openOutputStream(output, "w")?.use { document.save(it) }
                ?: throw IOException("Could not create the optimized PDF.")
        }
    }

    private fun parsePageNumbers(raw: String, pageCount: Int): List<Int> {
        val values = raw.split(',').map { it.trim().toIntOrNull() ?: throw IllegalArgumentException("Enter page numbers separated by commas, e.g. 1,3,5.") }
        require(values.isNotEmpty() && values.distinct().size == values.size) { "Page numbers must be unique." }
        require(values.all { it in 1..pageCount }) { "Page numbers must be between 1 and $pageCount." }
        return values
    }

    fun deletePages(context: Context, input: Uri, output: Uri, pagesToDelete: String) {
        init(context)
        val stream = context.contentResolver.openInputStream(input) ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { source ->
            require(source.numberOfPages in 1..300) { "For safety, this tool supports PDFs with up to 300 pages." }
            val indexes = parsePageNumbers(pagesToDelete, source.numberOfPages).map { it - 1 }.sortedDescending()
            require(indexes.size < source.numberOfPages) { "You cannot delete every page." }
            indexes.forEach { source.removePage(it) }
            context.contentResolver.openOutputStream(output, "w")?.use { source.save(it) }
                ?: throw IOException("Could not create the edited PDF.")
        }
    }

    fun reorderPages(context: Context, input: Uri, output: Uri, pageOrder: String) {
        init(context)
        val stream = context.contentResolver.openInputStream(input) ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { source ->
            val count = source.numberOfPages
            require(count in 1..300) { "For safety, this tool supports PDFs with up to 300 pages." }
            val order = parsePageNumbers(pageOrder, count)
            require(order.size == count && order.toSet() == (1..count).toSet()) { "Enter every page exactly once, e.g. 3,1,2 for a 3-page PDF." }
            PDDocument().use { result ->
                order.forEach { pageNo -> result.importPage(source.getPage(pageNo - 1)) }
                context.contentResolver.openOutputStream(output, "w")?.use { result.save(it) }
                    ?: throw IOException("Could not create the reordered PDF.")
            }
        }
    }

    fun rotateSelectedPages(context: Context, input: Uri, output: Uri, pageNumbers: String, degrees: Int) {
        require(degrees in listOf(90, 180, 270)) { "Choose 90, 180 or 270 degrees." }
        init(context)
        val stream = context.contentResolver.openInputStream(input) ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { document ->
            require(document.numberOfPages in 1..300) { "For safety, this tool supports PDFs with up to 300 pages." }
            parsePageNumbers(pageNumbers, document.numberOfPages).forEach { pageNo ->
                val page = document.getPage(pageNo - 1)
                page.rotation = (page.rotation + degrees) % 360
            }
            context.contentResolver.openOutputStream(output, "w")?.use { document.save(it) }
                ?: throw IOException("Could not create the rotated PDF.")
        }
    }

    fun addWatermark(context: Context, input: Uri, output: Uri, watermark: String) {
        require(watermark.isNotBlank() && watermark.length <= 60) { "Watermark must contain 1–60 characters." }
        require(watermark.all { it.code in 32..126 }) { "Use basic English letters, numbers and punctuation for this watermark." }
        init(context)
        val stream = context.contentResolver.openInputStream(input) ?: throw IOException("Could not open the PDF.")
        PDDocument.load(stream).use { document ->
            require(document.numberOfPages in 1..300) { "For safety, this tool supports PDFs with up to 300 pages." }
            document.pages.forEach { page ->
                PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true).use { content ->
                    content.saveGraphicsState()
                    content.setNonStrokingColor(170, 170, 170)
                    content.beginText()
                    content.setFont(PDType1Font.HELVETICA_BOLD, 34f)
                    content.newLineAtOffset(page.mediaBox.width * 0.18f, page.mediaBox.height * 0.48f)
                    content.showText(watermark)
                    content.endText()
                    content.restoreGraphicsState()
                }
            }
            context.contentResolver.openOutputStream(output, "w")?.use { document.save(it) }
                ?: throw IOException("Could not create the watermarked PDF.")
        }
    }

}
