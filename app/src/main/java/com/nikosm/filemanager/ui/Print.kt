package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.TextCodec
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import kotlin.math.min

/** File types the app knows how to send to Android's print system. */
fun isPrintable(name: String): Boolean = isPdf(name) || isImage(name) || isText(name)

/**
 * Printing through Android's PrintManager (the system print dialog — a printer service or "Save as
 * PDF" lives there). PDFs are streamed to the print job as they are; an image becomes a one-page
 * PDF; text is laid out as monospaced A4 pages. Call it with an Activity context: the system
 * dialog needs one.
 */
suspend fun launchPrint(
    context: Context,
    storageId: String,
    path: FsPath,
    displayName: String = path.name,
): Result<Unit> = try {
    when {
        isPdf(displayName) -> {
            val fs = FsFactory.resolve(context, AppStore(context), storageId)
                ?: error(Tr.t("Storage not available"))
            withContext(Dispatchers.Main) {
                printManager(context).print(displayName, FsPdfPrintAdapter(fs, path, displayName), null)
            }
        }
        isImage(displayName) -> {
            val fs = FsFactory.resolve(context, AppStore(context), storageId)
                ?: error(Tr.t("Storage not available"))
            val bitmap = withContext(Dispatchers.IO) { decodeSampled(fs, path) }
                ?: error(Tr.t("Could not decode the image"))
            val pdf = withContext(Dispatchers.Default) { bitmapToPdf(bitmap, displayName) }
            withContext(Dispatchers.Main) {
                printManager(context).print(displayName, BytesPrintAdapter(pdf, displayName), null)
            }
        }
        isText(displayName) -> {
            val fs = FsFactory.resolve(context, AppStore(context), storageId)
                ?: error(Tr.t("Storage not available"))
            launchPrintText(context, displayName) {
                TextCodec.decode(fs.openRead(path).use { it.readBytes() }).text
            }.getOrThrow()
        }
        else -> error(Tr.t("This file type can't be printed"))
    }
    Result.success(Unit)
} catch (e: Exception) {
    Result.failure(e)
}

/** Prints arbitrary text: the editor's current buffer, or a text file read by [read]. */
suspend fun launchPrintText(
    context: Context,
    jobName: String,
    read: suspend () -> String,
): Result<Unit> = try {
    val text = withContext(Dispatchers.IO) { read() }
    val pdf = withContext(Dispatchers.Default) { textToPdf(text, jobName) }
    withContext(Dispatchers.Main) {
        printManager(context).print(jobName, BytesPrintAdapter(pdf, jobName), null)
    }
    Result.success(Unit)
} catch (e: Exception) {
    Result.failure(e)
}

private fun printManager(context: Context): PrintManager =
    context.getSystemService(Context.PRINT_SERVICE) as PrintManager

/** A4 in PostScript points (72 dpi) — what the platform print dialog expects. */
private const val PAGE_W = 595
private const val PAGE_H = 842
private const val MARGIN = 36

/** Streams an existing PDF (local or SMB/SFTP) straight into the print job, off the main thread. */
private class FsPdfPrintAdapter(
    private val fs: Fs,
    private val path: FsPath,
    private val name: String,
) : PrintDocumentAdapter() {
    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        val info = PrintDocumentInfo.Builder(name)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .build()
        callback.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            try {
                FileOutputStream(destination.fileDescriptor).use { out ->
                    runBlocking { fs.openRead(path) }.use { input -> input.copyTo(out) }
                }
                main.post { callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES)) }
            } catch (e: Exception) {
                main.post { callback.onWriteFailed(e.message) }
            }
        }.start()
    }
}

private class BytesPrintAdapter(
    private val pdf: ByteArray,
    private val name: String,
) : PrintDocumentAdapter() {
    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback,
        extras: Bundle?,
    ) {
        val info = PrintDocumentInfo.Builder(name)
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
            .build()
        callback.onLayoutFinished(info, true)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback,
    ) {
        try {
            FileOutputStream(destination.fileDescriptor).use { it.write(pdf) }
            callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
        } catch (e: Exception) {
            callback.onWriteFailed(e.message)
        }
    }
}

/** One image on one A4 page, scaled to fit inside the margins and centred. */
private fun bitmapToPdf(bitmap: Bitmap, @Suppress("UNUSED_PARAMETER") name: String): ByteArray {
    val doc = PdfDocument()
    try {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create())
        val availW = (PAGE_W - 2 * MARGIN).toFloat()
        val availH = (PAGE_H - 2 * MARGIN).toFloat()
        val scale = min(availW / bitmap.width, availH / bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val left = (PAGE_W - w) / 2f
        val top = (PAGE_H - h) / 2f
        page.canvas.drawBitmap(bitmap, null, RectF(left, top, left + w, top + h), null)
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        return out.toByteArray()
    } finally {
        doc.close()
    }
}

/**
 * Plain text as monospaced A4 pages: lines wrap with Paint.breakText, tabs become 4 spaces, and
 * every page gets a small footer with the file name and "page / total".
 */
private fun textToPdf(text: String, name: String): ByteArray {
    val paint = Paint().apply {
        textSize = 9f
        typeface = Typeface.MONOSPACE
        color = AndroidColor.BLACK
        isAntiAlias = true
    }
    val footer = Paint().apply {
        textSize = 7f
        color = AndroidColor.GRAY
    }
    val maxW = (PAGE_W - 2 * MARGIN).toFloat()
    val lineHeight = paint.fontSpacing
    val footerH = footer.fontSpacing + 8f
    val usableH = PAGE_H - 2 * MARGIN - footerH
    val linesPerPage = (usableH / lineHeight).toInt().coerceAtLeast(1)

    val lines = ArrayList<String>()
    val clean = text.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ")
    for (raw in clean.split('\n')) {
        if (raw.isEmpty()) {
            lines += ""
            continue
        }
        var start = 0
        while (start < raw.length) {
            val count = paint.breakText(raw, start, raw.length, true, maxW, null).coerceAtLeast(1)
            lines += raw.substring(start, start + count)
            start += count
        }
    }
    if (lines.isEmpty()) lines += ""
    val pageCount = (lines.size + linesPerPage - 1) / linesPerPage

    val doc = PdfDocument()
    try {
        for (p in 0 until pageCount) {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, p + 1).create())
            val canvas = page.canvas
            var y = MARGIN + paint.textSize
            for (i in p * linesPerPage until min((p + 1) * linesPerPage, lines.size)) {
                canvas.drawText(lines[i], MARGIN.toFloat(), y, paint)
                y += lineHeight
            }
            val footerY = (PAGE_H - MARGIN / 2).toFloat()
            canvas.drawText(name.take(60), MARGIN.toFloat(), footerY, footer)
            val label = "${p + 1} / $pageCount"
            canvas.drawText(label, PAGE_W - MARGIN - footer.measureText(label), footerY, footer)
            doc.finishPage(page)
        }
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        return out.toByteArray()
    } finally {
        doc.close()
    }
}
