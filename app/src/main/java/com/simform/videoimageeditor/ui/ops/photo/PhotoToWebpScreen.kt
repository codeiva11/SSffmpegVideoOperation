package com.simform.videoimageeditor.ui.ops.photo

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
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
 * Photo to WebP (libwebp) — the fast small-format option. Lossy at
 * the quality below with compression_level 6 (the strongest libwebp
 * effort): about 25–35% smaller than JPG at the same visible
 * quality, and most apps and galleries open .webp. Lossless mode
 * is best for graphics, screenshots and text (it ignores the
 * quality value). Alpha is preserved either way. EXIF orientation
 * is applied, so the output displays the right way up. Output is
 * named after the input photo, never overwriting an existing file.
 * Default is quality 80.
 */
enum class WebpQuality(val q: Int, val label: String) {
    Q75(75, "Quality 75 (smaller)"),
    Q80(80, "Quality 80"),
    Q85(85, "Quality 85"),
    Q90(90, "Quality 90 (best)")
}

data class PhotoToWebpState(
    val inputPath: String? = null,
    val inputSize: String? = null,
    val quality: WebpQuality = WebpQuality.Q80,
    val lossless: Boolean = false,
    val outputPath: String? = null,
    val outputSize: String? = null,
    val savedPercent: Int? = null,
    val log: String = "",
    val isRunning: Boolean = false,
    val error: String? = null
)

sealed interface PhotoToWebpEvent {
    data class PhotoPicked(val paths: List<String>) : PhotoToWebpEvent
    data class QualitySelected(val quality: WebpQuality) : PhotoToWebpEvent
    data class LosslessToggled(val lossless: Boolean) : PhotoToWebpEvent
    data class Convert(val outputPath: String) : PhotoToWebpEvent
    data object Cancel : PhotoToWebpEvent
    data class LogReceived(val text: String) : PhotoToWebpEvent
    data object Succeeded : PhotoToWebpEvent
    data object Failed : PhotoToWebpEvent
}

class PhotoToWebpViewModel :
    OperationViewModel<PhotoToWebpState, PhotoToWebpEvent>(PhotoToWebpState()) {
    private val queries = FFmpegQueryExtension()

    override fun onEvent(event: PhotoToWebpEvent) {
        when (event) {
            is PhotoToWebpEvent.PhotoPicked -> {
                val path = event.paths.firstOrNull()
                if (path == null) {
                    setState { copy(error = "Photo not selected") }
                    return
                }
                setState {
                    copy(
                        inputPath = path,
                        inputSize = Common.getFileSize(File(path)),
                        outputPath = null,
                        outputSize = null,
                        savedPercent = null,
                        error = null
                    )
                }
            }
            is PhotoToWebpEvent.QualitySelected -> setState { copy(quality = event.quality) }
            is PhotoToWebpEvent.LosslessToggled -> setState { copy(lossless = event.lossless) }
            is PhotoToWebpEvent.Convert -> {
                val input = state.value.inputPath ?: return
                val quality = state.value.quality
                val lossless = state.value.lossless
                setState { copy(isRunning = true, log = "", outputPath = event.outputPath, outputSize = null, savedPercent = null, error = null) }
                Thread {
                    val query = queries.photoToWebp(input, event.outputPath, quality.q, lossless)
                    executeQuery(
                        query,
                        onLog = { onEvent(PhotoToWebpEvent.LogReceived(it.text)) },
                        onSuccess = { onEvent(PhotoToWebpEvent.Succeeded) },
                        onCancel = { setState { copy(isRunning = false) } },
                        onFailed = { onEvent(PhotoToWebpEvent.Failed) },
                        label = "Converting photo to WebP"
                    )
                }.start()
            }
            PhotoToWebpEvent.Cancel -> {
                cancelRunning()
                setState { copy(isRunning = false) }
            }
            is PhotoToWebpEvent.LogReceived -> setState { copy(log = event.text) }
            PhotoToWebpEvent.Succeeded -> {
                val (size, saved) = outputResult()
                setState { copy(isRunning = false, outputSize = size, savedPercent = saved) }
            }
            PhotoToWebpEvent.Failed -> setState { copy(isRunning = false, error = "Failed") }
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
fun PhotoToWebpScreen(
    onBack: () -> Unit,
    viewModel: PhotoToWebpViewModel = viewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberFilePicker { paths ->
        viewModel.onEvent(PhotoToWebpEvent.PhotoPicked(paths))
    }
    OperationScaffold(title = stringResource(R.string.photo_to_webp), onBack = onBack) {
        PickFileRow(
            label = stringResource(R.string.input_path),
            path = state.inputPath,
            buttonText = stringResource(R.string.uploadImage)
        ) { picker.pickImage() }
        state.inputSize?.let { Text("Input file Size : $it") }
        Text(
            "Converts the photo to WebP — about 25–35% smaller than " +
                "JPG at the same visible quality, and most apps and " +
                "galleries open it. Lossless is best for graphics, " +
                "screenshots and text; for photos use a quality below. " +
                "EXIF orientation is applied, so the output displays " +
                "the right way up.",
            style = MaterialTheme.typography.bodySmall
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { viewModel.onEvent(PhotoToWebpEvent.LosslessToggled(!state.lossless)) }
                .padding(vertical = 4.dp)
        ) {
            Checkbox(
                checked = state.lossless,
                onCheckedChange = { viewModel.onEvent(PhotoToWebpEvent.LosslessToggled(it)) }
            )
            Text("Lossless (best for graphics, screenshots and text)")
        }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            WebpQuality.entries.forEach { quality ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !state.lossless) { viewModel.onEvent(PhotoToWebpEvent.QualitySelected(quality)) }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(
                        selected = state.quality == quality,
                        enabled = !state.lossless,
                        onClick = { viewModel.onEvent(PhotoToWebpEvent.QualitySelected(quality)) }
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
                    PhotoToWebpEvent.Convert(
                        Common.getFilePath(
                            context,
                            Common.PHOTO_WEBP,
                            state.inputPath?.let { File(it).nameWithoutExtension }
                        )
                    )
                )
            },
            onCancel = { viewModel.onEvent(PhotoToWebpEvent.Cancel) }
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
