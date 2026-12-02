package com.simform.videoimageeditor.ui.ops.pdf

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.Loader
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * On-device PDF compression with the 2026 PdfBox-Android library
 * (ainceborn/PdfBox-Android 2.0.27.7 via JitPack — the maintained fork;
 * NOT the stale 2023 tom-roush 2.0.27.0). Core is PDFBox 2.0.27: there
 * is no PDFBox 3.x Android port (desktop 3.x uses java.awt and cannot
 * run on Android), so 2.0.27.7 is the newest Android option in 2026.
 *
 * How it works: walk every page's image XObjects (recursing into Form
 * XObjects), downsample oversized images to the preset DPI and re-encode
 * them as JPEG at the preset quality, then save to a NEW file. The
 * output is kept only when it is actually smaller than the input.
 *
 * Verified against the fork source at tag 2.0.27.7 (not the desktop
 * samples — those import org.apache.pdfbox and java.awt and do NOT
 * compile here): the load API is com.tom_roush.pdfbox.Loader.loadPDF
 * (PDDocument.load does not exist in this port), images decode to
 * android.graphics.Bitmap, and JPEGFactory.createFromImage(document,
 * bitmap, quality) takes quality 0..1. The JitPack AAR for 2.0.27.7 was
 * downloaded and checked before this code was written: it contains
 * com.tom_roush.pdfbox.Loader, PDFBoxResourceLoader, PDDocument and
 * JPEGFactory.
 *
 * Honest limits (same as the research): scanned / image-heavy PDFs
 * shrink a lot (40–90%); text-only PDFs barely shrink (5–20%);
 * already-compressed images barely shrink and gain a lossy generation,
 * so they are skipped; PDFBox cannot subset fonts on save; vector
 * content does not shrink. Signed PDFs are refused (rewriting would
 * invalidate the signature); PDF/A files are refused (rewriting could
 * break compliance); password-protected PDFs throw
 * InvalidPasswordException (no password entry in v1).
 */
enum class PdfPreset(val targetDpi: Float, val jpegQuality: Float, val label: String) {
    BALANCED(150f, 0.72f, "Balanced (150 DPI, JPEG quality 72%)"),
    SMALL(110f, 0.60f, "Small (110 DPI, JPEG quality 60%)")
}

/** Refusal with a plain user-facing reason (signed / PDF/A). */
class PdfRefusedException(message: String) : Exception(message)

data class PdfCompressResult(
    val inputBytes: Long,
    val outputBytes: Long,
    val imagesReplaced: Int,
    val imagesSkipped: Int,
    val pages: Int
) {
    val reductionPct: Int
        get() = if (inputBytes <= 0) 0
        else ((inputBytes - outputBytes) * 100.0 / inputBytes).toInt()
}

private class PdfCounters(var replaced: Int = 0, var skipped: Int = 0)

object PdfCompressor {
    private val initialized = AtomicBoolean(false)

    /** One-time resource load; safe to call again (no-op after the first). */
    fun ensureInitialized(context: Context) {
        if (initialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    /**
     * Compress [input] into [output] (must be a DIFFERENT file — never
     * save over the input). Runs on the caller's thread; call off the UI
     * thread. [onProgress] receives plain log lines. [isCancelled] is
     * polled between pages and images; on cancel the partial output is
     * deleted and CancellationException is thrown.
     *
     * Returns null when the compressed file is NOT smaller than the
     * input (the output is deleted and the original should be kept).
     * @throws InvalidPasswordException for a password-protected PDF.
     * @throws PdfRefusedException for a signed or PDF/A PDF.
     */
    @Throws(InvalidPasswordException::class, PdfRefusedException::class, IOException::class)
    fun compress(
        input: File,
        output: File,
        preset: PdfPreset,
        onProgress: (String) -> Unit,
        isCancelled: () -> Boolean
    ): PdfCompressResult? {
        require(input != output) { "Never save over the input file" }
        var pageCount = 0
        val counters = PdfCounters()
        try {
            Loader.loadPDF(input, MemoryUsageSetting.setupTempFileOnly().streamCache).use { doc ->
                checkNotRefused(doc, onProgress)
                pageCount = doc.numberOfPages
                val seen = HashSet<COSBase>()
                var pageIndex = 0
                for (page in doc.pages) {
                    pageIndex++
                    if (isCancelled()) throw CancellationException()
                    val mediaBox = page.mediaBox
                    val maxW = ((mediaBox.width / 72f) * preset.targetDpi).toInt().coerceAtLeast(600)
                    val maxH = ((mediaBox.height / 72f) * preset.targetDpi).toInt().coerceAtLeast(600)
                    recompressResources(doc, page.resources, maxW, maxH, preset, seen, isCancelled, counters)
                    onProgress("Page $pageIndex/$pageCount — ${counters.replaced} images recompressed")
                }
                doc.save(output)
            }
        } catch (e: CancellationException) {
            output.delete()
            throw e
        }
        // Validate: the compressed file must open and hold the same pages.
        Loader.loadPDF(output).use { check ->
            if (check.numberOfPages != pageCount) {
                output.delete()
                throw IOException("Compressed file failed validation (page count changed)")
            }
        }
        val result = PdfCompressResult(
            inputBytes = input.length(),
            outputBytes = output.length(),
            imagesReplaced = counters.replaced,
            imagesSkipped = counters.skipped,
            pages = pageCount
        )
        if (result.outputBytes >= result.inputBytes) {
            output.delete()
            return null
        }
        return result
    }

    /**
     * Signed PDFs are refused; PDF/A files are refused; a form is only a
     * warning (fields are kept — nothing here flattens them — but the user
     * should check them after). Any failure reading the metadata just
     * skips that check instead of blocking the whole file.
     */
    private fun checkNotRefused(doc: PDDocument, onProgress: (String) -> Unit) {
        if (doc.signatureDictionaries.isNotEmpty()) {
            throw PdfRefusedException(
                "This PDF is digitally signed — compressing it would invalidate the signature."
            )
        }
        try {
            val metadata = doc.documentCatalog.metadata
            if (metadata != null) {
                val xmp = metadata.exportXMPMetadata().use { it.readBytes().toString(Charsets.UTF_8) }
                if ("pdfaid:part" in xmp) {
                    throw PdfRefusedException(
                        "This is a PDF/A file — rewriting it could break its compliance."
                    )
                }
            }
        } catch (e: PdfRefusedException) {
            throw e
        } catch (e: Exception) {
            // Unreadable metadata: the check is skipped, the file is not blocked.
        }
        try {
            if (doc.documentCatalog.acroForm != null) {
                onProgress("Note: this PDF has form fields — they are kept, please check them after compressing.")
            }
        } catch (e: Exception) {
            // AcroForm check failure is not a reason to block the file.
        }
    }

    private fun recompressResources(
        doc: PDDocument,
        resources: PDResources?,
        maxW: Int,
        maxH: Int,
        preset: PdfPreset,
        seen: HashSet<COSBase>,
        isCancelled: () -> Boolean,
        counters: PdfCounters
    ) {
        if (resources == null) return
        for (name in resources.xObjectNames) {
            if (isCancelled()) throw CancellationException()
            val xObject = try {
                resources.getXObject(name)
            } catch (e: Exception) {
                counters.skipped++
                continue
            } ?: continue
            // Images nested inside a Form XObject are not top-level page
            // resources — recurse with the same page dimensions.
            if (xObject is PDFormXObject) {
                recompressResources(doc, xObject.resources, maxW, maxH, preset, seen, isCancelled, counters)
                continue
            }
            if (xObject !is PDImageXObject) continue
            if (!seen.add(xObject.cosObject)) continue // shared image: done once
            recompressImage(doc, resources, name, xObject, maxW, maxH, preset, counters)
        }
    }

    private fun recompressImage(
        doc: PDDocument,
        resources: PDResources,
        name: COSName,
        image: PDImageXObject,
        maxW: Int,
        maxH: Int,
        preset: PdfPreset,
        counters: PdfCounters
    ) {
        val w = image.width
        val h = image.height
        // Tiny icons/logos: re-encoding them buys nothing.
        if (w * h < 200_000) {
            counters.skipped++
            return
        }
        val suffix = try {
            image.suffix
        } catch (e: Exception) {
            null
        }
        // Already-compressed formats: re-encoding them only adds a lossy
        // generation for ~no gain, so they are left untouched.
        if (suffix == "ccitt" || suffix == "jbig2" || suffix == "jpx" || suffix == "jp2") {
            counters.skipped++
            return
        }
        // Already a sensibly-sized JPEG: leave it alone.
        if (suffix == "jpg" && w <= maxW && h <= maxH) {
            counters.skipped++
            return
        }
        // 1-bit images are already near-optimal (CCITT); re-encoding an
        // ARGB-decoded copy would only grow them.
        if (image.bitsPerComponent == 1) {
            counters.skipped++
            return
        }
        val bitmap: Bitmap? = try {
            image.image
        } catch (e: Exception) {
            null
        }
        if (bitmap == null) {
            counters.skipped++
            return
        }
        var scaled: Bitmap? = null
        try {
            scaled = downsample(bitmap, maxW, maxH)
            val replacement = if (scaled.hasAlpha()) {
                // Transparency or line art: JPEG would smear it — lossless.
                LosslessFactory.createFromImage(doc, scaled)
            } else {
                JPEGFactory.createFromImage(doc, scaled, preset.jpegQuality)
            }
            resources.put(name, replacement)
            counters.replaced++
        } catch (e: Exception) {
            // A failed image is left as-is; the rest of the PDF still shrinks.
            counters.skipped++
        } finally {
            bitmap.recycle()
            if (scaled != null && scaled !== bitmap) scaled.recycle()
        }
    }

    private fun downsample(src: Bitmap, maxW: Int, maxH: Int): Bitmap {
        val scale = minOf(1f, minOf(maxW / src.width.toFloat(), maxH / src.height.toFloat()))
        if (scale >= 1f) return src
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).toInt().coerceAtLeast(1),
            (src.height * scale).toInt().coerceAtLeast(1),
            true
        )
    }
}
