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
 * Photo to AVIF (libaom-av1, still-picture mode) — the default
 * photo compression: the smallest files of any format here,
 * roughly half the size of JPG at the same visible quality.
 * Encoding is slow (seconds per photo; cpu-used 6 with row
 * multithreading) and .avif needs Android 12 or newer to open
 * in other apps. Transparency is NOT kept (yuv420p). EXIF
 * orientation is applied, so the output displays the right way
 * up. Output is named after the input photo, never overwriting
 * an existing file. Default is CRF 30 (smallest), listed first.
 */
enum class AvifQuality(val crf: Int, val label: String) {
    CRF30(30, "Smallest (CRF 30)"),
    CRF28(28, "Balanced (CRF 28)"),
    CRF24(24, "Best quality (CRF 24, slowest)")
}

data class PhotoToAvifState(
    val inputPath: String? = null,
    val inputSize: String? = null,
    val quality: AvifQuality = AvifQuality.CRF30,
    val outputPath: String? = null,
    val outputSize: String? = null,
    val savedPercent: Int? = null,
    val log: String = "",
    val isRunning: Boolean = false,
    val error: String? = null
)

sealed interface PhotoToAvifEvent {
    data class PhotoPicked(val paths: List<String>) : PhotoToAvifEvent
    data class QualitySelected(val quality: AvifQuality) : PhotoToAvifEvent
    data class Convert(val outputPath: String) : PhotoToAvifEvent
    data object Cancel : PhotoToAvifEvent
    data class LogReceived(val text: String) : PhotoToAvifEvent
    data object Succeeded : PhotoToAvifEvent
    data object Failed : PhotoToAvifEvent
}

class PhotoToAvifViewModel :
    OperationViewModel<PhotoToAvifState, PhotoToAvifEvent>(PhotoToAvifState()) {
    private val queries = FFmpegQueryExtension()

    override fun onEvent(event: PhotoToAvifEvent) {
        when (event) {
            is PhotoToAvifEvent.PhotoPicked -> {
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
            is PhotoToAvifEvent.QualitySelected -> setState { copy(quality = event.quality) }
            is PhotoToAvifEvent.Convert -> {
                val input = state.value.inputPath ?: return
                val quality = state.value.quality
                setState { copy(isRunning = true, log = "", outputPath = event.outputPath, outputSize = null, savedPercent = null, error = null) }
                Thread {
                    val query = queries.photoToAvif(input, event.outputPath, quality.crf)
                    executeQuery(
                        query,
                        onLog = { onEvent(PhotoToAvifEvent.LogReceived(it.text)) },
                        onSuccess = { onEvent(PhotoToAvifEvent.Succeeded) },
                        onCancel = { setState { copy(isRunning = false) } },
                        onFailed = { onEvent(PhotoToAvifEvent.Failed) },
                        label = "Converting photo to AVIF"
                    )
                }.start()
            }
            PhotoToAvifEvent.Cancel -> {
                cancelRunning()
                setState { copy(isRunning = false) }
            }
            is PhotoToAvifEvent.LogReceived -> setState { copy(log = event.text) }
            PhotoToAvifEvent.Succeeded -> {
                val (size, saved) = outputResult()
                setState { copy(isRunning = false, outputSize = size, savedPercent = saved) }
            }
            PhotoToAvifEvent.Failed -> setState { copy(isRunning = false, error = "Failed") }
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
fun PhotoToAvifScreen(
    onBack: () -> Unit,
    viewModel: PhotoToAvifViewModel = viewModel()
) {
    val state by viewModel.state.collectAsState()
    val context = LocalContext.current
    val picker = rememberFilePicker { paths ->
        viewModel.onEvent(PhotoToAvifEvent.PhotoPicked(paths))
    }
    OperationScaffold(title = stringResource(R.string.photo_to_avif), onBack = onBack) {
        PickFileRow(
            label = stringResource(R.string.input_path),
            path = state.inputPath,
            buttonText = stringResource(R.string.uploadImage)
        ) { picker.pickImage() }
        state.inputSize?.let { Text("Input file Size : $it") }
        Text(
            "Converts the photo to AVIF — the smallest files of any " +
                "format here, roughly half the size of JPG at the same " +
                "visible quality. Encoding is slow (seconds per photo) " +
                "and .avif needs Android 12 or newer to open in other " +
                "apps. Transparency is not kept. EXIF orientation is " +
                "applied, so the output displays the right way up.",
            style = MaterialTheme.typography.bodySmall
        )
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AvifQuality.entries.forEach { quality ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.onEvent(PhotoToAvifEvent.QualitySelected(quality)) }
                        .padding(vertical = 4.dp)
                ) {
                    RadioButton(
                        selected = state.quality == quality,
                        onClick = { viewModel.onEvent(PhotoToAvifEvent.QualitySelected(quality)) }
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
                    PhotoToAvifEvent.Convert(
                        Common.getFilePath(
                            context,
                            Common.PHOTO_AVIF,
                            state.inputPath?.let { File(it).nameWithoutExtension }
                        )
                    )
                )
            },
            onCancel = { viewModel.onEvent(PhotoToAvifEvent.Cancel) }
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
