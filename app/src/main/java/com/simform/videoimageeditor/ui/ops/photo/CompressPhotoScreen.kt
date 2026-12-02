package com.simform.videoimageeditor.ui.ops.photo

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
import com.simform.videooperations.Common
import com.simform.videooperations.FFmpegQueryExtension
import java.io.File

/**
 * Compress Photo — same format out as in. JPG photos stay JPG
 * (re-encoded with the mjpeg encoder at the quality below, optimal
 * Huffman tables, trellis quantization); PNG photos stay PNG
 * (re-packed losslessly at zlib level 9, mixed prediction — the
 * strongest lossless PNG settings FFmpeg offers). The quality
 * selector only affects JPG photos: PNG always uses maximum
 * lossless compression. Savings on JPG are modest and come from
 * the quality drop; an already-optimal PNG may barely shrink.
 * EXIF orientation is applied, so the output displays the right
 * way up instead of carrying a rotation tag. Output is named
 * after the input photo, never overwriting an existing file.
 * Default is Balanced (q 4).
 */
enum class CompressPhotoQuality(val q: Int, val label: String) {
    HIGH(3, "High quality (JPEG q 3)"),
    BALANCED(4, "Balanced (JPEG q 4)"),
    SMALLER(6, "Smaller file (JPEG q 6)")
}

data class CompressPhotoState(
    val inputPath: String? = null,
    val inputSize: String? = null,
    val isJpegInput: Boolean = false,
    val quality: CompressPhotoQuality = CompressPhotoQuality.BALANCED,
    val outputPath: String? = null,
    val outputSize: String? = null,
    val savedPercent: Int? = null,
    val log: String = "",
    val isRunning: Boolean = false,
    val error: String? = null
)

sealed interface CompressPhotoEvent {
    data class PhotoPicked(val paths: List<String>) : CompressPhotoEvent
    data class QualitySelected(val quality: CompressPhotoQuality) : CompressPhotoEvent
    data class Compress(val outputPath: String) : CompressPhotoEvent
    data object Cancel : CompressPhotoEvent
    data class LogReceived(val text: String) : CompressPhotoEvent
    data object Succeeded : CompressPhotoEvent
    data object Failed : CompressPhotoEvent
}

class CompressPhotoViewModel :
    OperationViewModel<CompressPhotoState, CompressPhotoEvent>(CompressPhotoState()) {
    private val queries = FFmpegQueryExtension()

    override fun onEvent(event: CompressPhotoEvent) {
        when (event) {
            is CompressPhotoEvent.PhotoPicked -> {
                val path = event.paths.firstOrNull()
                if (path == null) {
                    setState { copy(error = "Photo not selected") }
                    return
                }
                val isJpeg = path.endsWith(".jpg", ignoreCase = true) ||
                    path.endsWith(".jpeg", ignoreCase = true)
                setState {
                    copy(
                        inputPath = path,
                        inputSize = Common.getFileSize(File(path)),
                        isJpegInput = isJpeg,
                        outputPath = null,
                        outputSize = null,
                        savedPercent = null,
                        error = null
                    )
                }
            }
            is CompressPhotoEvent.QualitySelected -> setState { copy(quality = event.quality) }
            is CompressPhotoEvent.Compress -> {
                val input = state.value.inputPath ?: return
                val quality = state.value.quality
                setState { copy(isRunning = true, log = "", outputPath = event.outputPath, outputSize = null, savedPercent = null, error = null) }
                Thread {
                    val query = queries.compressPhoto(input, event.outputPath, quality.q)
                    executeQuery(
                        query,
                        onLog = { onEvent(CompressPhotoEvent.LogReceived(it.text)) },
                        onSuccess = { onEvent(CompressPhotoEvent.Succeeded) },
                        onCancel = { setState { copy(isRunning = false) } },
                        onFailed = { onEvent(CompressPhotoEvent.Failed) },
                        label = "Compressing photo"
                    )
                }.start()
            }
            CompressPhotoEvent.Cancel -> {
                cancelRunning()
                setState { copy(isRunning = false) }
            }
            is CompressPhotoEvent.LogReceived -> setState { copy(log = event.text) }
            CompressPhotoEvent.Succeeded -> {
                val (size, saved) = outputResult()
                setState { copy(isRunning = false, outputSize = size, savedPercent = saved) }
            }
            CompressPhotoEvent.Failed -> setState { copy(isRunning = false, error = "Failed") }
        }
    }

    /**
     * Output size + saved percent vs the input, or nulls when the
     * files cannot be read. Saved can be negative (output larger
     * than input) — the screen says so plainly instead of hiding it.
     */
    private fun outputResult(): Pair<String?, Int?> {
        val input = state.value.inputPath ?: return null to null
        val output = state.value.outputPath ?: return null to null
        val inFile = File(input)
        val outFile = File(output)
        if (!inFile.isFile || !outFile.isFile || inFile.length() <= 0) return null to null
        val saved = ((inFile.length() - outFile.length()) * 100.0 / inFile.length()).toInt()
        return Common.getFileSize(outFile) to saved
    }
}

@Composable
fun CompressPhotoScreen(
    onBack: () -> Unit,
    viewModel: CompressPhotoViewModel = viewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberFilePicker { paths ->
        viewModel.onEvent(CompressPhotoEvent.PhotoPicked(paths))
    }
    OperationScaffold(title = stringResource(R.string.compress_photo), onBack = onBack) {
        PickFileRow(
            label = stringResource(R.string.input_path),
            path = state.inputPath,
            buttonText = stringResource(R.string.uploadImage)
        ) { picker.pickImage() }
        state.inputSize?.let { Text("Input file Size : $it") }
        Text(
            "Same format out as in: JPG photos stay JPG, PNG photos " +
                "stay PNG. The quality below only affects JPG photos — " +
                "PNG always uses maximum lossless compression. Savings " +
                "on JPG are modest and come from the quality drop; an " +
                "already-optimal PNG may barely shrink. EXIF orientation " +
                "is applied, so the output displays the right way up.",
            style = MaterialTheme.typography.bodySmall
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            CompressPhotoQuality.entries.forEach { quality ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.onEvent(CompressPhotoEvent.QualitySelected(quality)) }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(
                        selected = state.quality == quality,
                        onClick = { viewModel.onEvent(CompressPhotoEvent.QualitySelected(quality)) }
                    )
                    Text(quality.label)
                }
            }
        }
        RunControls(
            running = state.isRunning,
            canRun = state.inputPath != null,
            runLabel = stringResource(R.string.compress),
            onRun = {
                viewModel.onEvent(
                    CompressPhotoEvent.Compress(
                        Common.getFilePath(
                            context,
                            if (state.isJpegInput) Common.PHOTO_JPG else Common.PHOTO_PNG,
                            state.inputPath?.let { File(it).nameWithoutExtension }
                        )
                    )
                )
            },
            onCancel = { viewModel.onEvent(CompressPhotoEvent.Cancel) }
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
        state.error?.let { ErrorText(it) }
    }
}
