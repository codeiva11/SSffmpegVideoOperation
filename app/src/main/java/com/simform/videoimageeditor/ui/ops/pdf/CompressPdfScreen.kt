package com.simform.videoimageeditor.ui.ops.pdf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.simform.videoimageeditor.R
import com.simform.videoimageeditor.ui.common.ErrorText
import com.simform.videoimageeditor.ui.common.OperationScaffold
import com.simform.videoimageeditor.ui.common.PickFileRow
import com.simform.videoimageeditor.ui.common.RunControls
import com.simform.videoimageeditor.ui.common.RunStatus
import com.simform.videoimageeditor.ui.mvi.OperationViewModel
import com.simform.videoimageeditor.ui.pick.rememberFilePicker
import com.simform.videoimageeditor.ui.service.EncodeService
import com.simform.videooperations.Common
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Compress PDF — recompress the images embedded in a PDF (downsample to
 * the preset DPI, re-encode as JPEG) and save a smaller copy. The
 * original file is never touched; the compressed copy is kept only
 * when it is actually smaller. Runs fully offline on the phone with
 * the 2026 PdfBox-Android library (ainceborn 2.0.27.7) — FFmpeg cannot
 * read or write PDFs, so this does not go through the video pipeline.
 *
 * Savings depend on the PDF: scanned / image-heavy PDFs shrink a lot
 * (40–90%); text-only PDFs barely shrink (5–20%); already-compressed
 * images are left alone. Signed and PDF/A files are refused;
 * password-protected PDFs need a password (not supported in v1).
 * Default is Balanced (150 DPI, JPEG quality 72%).
 */
data class CompressPdfState(
    val inputPath: String? = null,
    val inputSize: String? = null,
    val preset: PdfPreset = PdfPreset.BALANCED,
    val outputPath: String? = null,
    val outputSize: String? = null,
    val savedPercent: Int? = null,
    val imagesReplaced: Int? = null,
    val note: String? = null,
    val log: String = "",
    val isRunning: Boolean = false,
    val error: String? = null
)

sealed interface CompressPdfEvent {
    data class PdfPicked(val paths: List<String>) : CompressPdfEvent
    data class PresetSelected(val preset: PdfPreset) : CompressPdfEvent
    data class Compress(val outputPath: String) : CompressPdfEvent
    data object Cancel : CompressPdfEvent
    data class LogReceived(val text: String) : CompressPdfEvent
    data class Succeeded(val result: PdfCompressResult) : CompressPdfEvent
    data object AlreadyOptimised : CompressPdfEvent
    data class Failed(val message: String) : CompressPdfEvent
}

class CompressPdfViewModel :
    OperationViewModel<CompressPdfState, CompressPdfEvent>(CompressPdfState()) {
    private val cancelled = AtomicBoolean(false)

    override fun onEvent(event: CompressPdfEvent) {
        when (event) {
            is CompressPdfEvent.PdfPicked -> {
                val path = event.paths.firstOrNull()
                if (path == null) {
                    setState { copy(error = "PDF not selected") }
                    return
                }
                if (!path.endsWith(".pdf", ignoreCase = true)) {
                    setState { copy(error = "Please pick a PDF file") }
                    return
                }
                setState {
                    copy(
                        inputPath = path,
                        inputSize = Common.getFileSize(File(path)),
                        outputPath = null,
                        outputSize = null,
                        savedPercent = null,
                        imagesReplaced = null,
                        note = null,
                        error = null
                    )
                }
            }
            is CompressPdfEvent.PresetSelected -> setState { copy(preset = event.preset) }
            is CompressPdfEvent.Compress -> {
                val input = state.value.inputPath ?: return
                val preset = state.value.preset
                cancelled.set(false)
                setState {
                    copy(
                        isRunning = true,
                        log = "",
                        outputPath = event.outputPath,
                        outputSize = null,
                        savedPercent = null,
                        imagesReplaced = null,
                        note = null,
                        error = null
                    )
                }
                Thread {
                    EncodeService.start("Compressing PDF")
                    try {
                        val result = PdfCompressor.compress(
                            File(input),
                            File(event.outputPath),
                            preset,
                            onProgress = { onEvent(CompressPdfEvent.LogReceived(it)) },
                            isCancelled = { cancelled.get() }
                        )
                        if (result == null) {
                            onEvent(CompressPdfEvent.AlreadyOptimised)
                        } else {
                            onEvent(CompressPdfEvent.Succeeded(result))
                        }
                    } catch (e: CancellationException) {
                        File(event.outputPath).delete()
                        setState { copy(isRunning = false) }
                    } catch (e: InvalidPasswordException) {
                        onEvent(
                            CompressPdfEvent.Failed(
                                "This PDF is password-protected — password entry is not supported yet."
                            )
                        )
                    } catch (e: PdfRefusedException) {
                        onEvent(CompressPdfEvent.Failed(e.message ?: "This PDF cannot be compressed."))
                    } catch (e: Exception) {
                        onEvent(CompressPdfEvent.Failed("Compression failed: ${e.message ?: "unknown error"}"))
                    } finally {
                        EncodeService.stop()
                    }
                }.start()
            }
            CompressPdfEvent.Cancel -> {
                cancelled.set(true)
                setState { copy(isRunning = false) }
            }
            is CompressPdfEvent.LogReceived -> setState { copy(log = event.text) }
            is CompressPdfEvent.Succeeded -> {
                val result = event.result
                val outFile = state.value.outputPath?.let { File(it) }
                setState {
                    copy(
                        isRunning = false,
                        outputSize = if (outFile != null && outFile.isFile) Common.getFileSize(outFile) else null,
                        savedPercent = result.reductionPct,
                        imagesReplaced = result.imagesReplaced
                    )
                }
            }
            CompressPdfEvent.AlreadyOptimised -> setState {
                copy(
                    isRunning = false,
                    note = "Already optimised — the compressed file was not smaller, so the original is kept."
                )
            }
            is CompressPdfEvent.Failed -> setState { copy(isRunning = false, error = event.message) }
        }
    }
}

@Composable
fun CompressPdfScreen(
    onBack: () -> Unit,
    viewModel: CompressPdfViewModel = viewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberFilePicker { paths ->
        viewModel.onEvent(CompressPdfEvent.PdfPicked(paths))
    }
    OperationScaffold(title = stringResource(R.string.compress_pdf), onBack = onBack) {
        PickFileRow(
            label = stringResource(R.string.input_path),
            path = state.inputPath,
            buttonText = stringResource(R.string.upload_pdf)
        ) { picker.pickPdf() }
        state.inputSize?.let { Text("Input file Size : $it") }
        Text(
            "The images inside the PDF are downsampled and re-encoded " +
                "as JPEG, and a smaller copy is saved — the original file " +
                "is never touched. Scanned and image-heavy PDFs shrink a " +
                "lot (40–90%); text-only PDFs barely shrink (5–20%). " +
                "Signed and PDF/A files are refused; password-protected " +
                "PDFs are not supported yet. Fully offline, on the phone.",
            style = MaterialTheme.typography.bodySmall
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PdfPreset.entries.forEach { preset ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.onEvent(CompressPdfEvent.PresetSelected(preset)) }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(
                        selected = state.preset == preset,
                        onClick = { viewModel.onEvent(CompressPdfEvent.PresetSelected(preset)) }
                    )
                    Text(preset.label)
                }
            }
        }
        RunControls(
            running = state.isRunning,
            canRun = state.inputPath != null,
            runLabel = stringResource(R.string.compress),
            onRun = {
                PdfCompressor.ensureInitialized(context)
                viewModel.onEvent(
                    CompressPdfEvent.Compress(
                        Common.getFilePath(
                            context,
                            Common.PDF,
                            state.inputPath?.let { File(it).nameWithoutExtension }
                        )
                    )
                )
            },
            onCancel = { viewModel.onEvent(CompressPdfEvent.Cancel) }
        )
        RunStatus(log = state.log, output = state.outputPath, running = state.isRunning)
        state.outputSize?.let { size ->
            val saved = state.savedPercent
            val note = when {
                saved == null -> "Output size : $size"
                saved >= 0 -> "Output size : $size — $saved% smaller than input"
                else -> "Output size : $size — ${-saved}% larger than input"
            }
            Text(note)
        }
        state.imagesReplaced?.let { Text("$it images recompressed") }
        state.note?.let { Text(it) }
        state.error?.let { ErrorText(it) }
    }
}
