package com.designprototype.workshop.ui.designworkshop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import com.designprototype.workshop.data.CleanPhotoCopy
import com.designprototype.workshop.data.CleanPhotoEngine
import com.designprototype.workshop.data.CleanPhotoOutcome
import com.designprototype.workshop.data.CleanPhotoEngines
import com.designprototype.workshop.data.MediaFileDto
import com.designprototype.workshop.data.Naming
import com.designprototype.workshop.data.OfflineMediaSpec
import com.designprototype.workshop.data.ServerReachability
import com.designprototype.workshop.data.WorkshopRepository
import com.designprototype.workshop.data.isConnectionFailure
import com.designprototype.workshop.data.offlineSavedMessage
import com.designprototype.workshop.data.serverDidNotAnswer
import com.designprototype.workshop.data.sessionExpired
import com.designprototype.workshop.data.userMessage
import com.designprototype.workshop.ui.AppToggle
import com.designprototype.workshop.ui.FieldCircularProgressIndicator
import com.designprototype.workshop.ui.Text
import com.designprototype.workshop.ui.field
import coil3.SingletonImageLoader
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CancelledException
import com.offlinetracer.pipeline.Resources
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

private const val DW_CLEAN_PLATE_EDGE: Int = 1600

private const val DW_CLEAN_WORKING_COPIES: Long = 5L

private const val DW_CLEAN_DIR: String = "clean-photo"

class DwCleanPhotoRefusal(message: String) : RuntimeException(message)

class DwCleanPlates(
    val before: ImageBitmap,
    val after: ImageBitmap,
    val width: Int,
    val height: Int,
    val derivation: JsonObject,
)

sealed interface DwCleanState {
    data object Working : DwCleanState
    class Ready(val plates: DwCleanPlates) : DwCleanState
    class Failed(val message: String) : DwCleanState
}

private sealed interface DwCleanSaved {
    class Uploaded(val copy: MediaFileDto) : DwCleanSaved
    class Queued(val message: String) : DwCleanSaved
}

@Composable
fun DwCleanPhotoDialog(
    original: MediaFileDto,
    readableUrl: String,
    repository: WorkshopRepository,
    onSaved: (MediaFileDto) -> Unit,
    onQueued: (String) -> Unit,
    onDismiss: () -> Unit,
    engine: CleanPhotoEngine = CleanPhotoEngines.current,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var evenOut by remember(original.id) { mutableStateOf(false) }
    var learned by remember(original.id) { mutableStateOf(false) }
    var photoSize by remember(original.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    var tiles by remember(original.id) { mutableStateOf<Pair<Int, Int>?>(null) }
    val learnedMounted = CleanPhotoCopy.offersLearnedDenoise()
    var state by remember(original.id) { mutableStateOf<DwCleanState>(DwCleanState.Working) }
    var saving by remember(original.id) { mutableStateOf(false) }
    var saveError by remember(original.id) { mutableStateOf<String?>(null) }
    val cleanedFile = remember(original.id) { dwCleanTarget(context, original) }

    LaunchedEffect(original.id, evenOut, learned) {
        state = DwCleanState.Working
        saveError = null
        tiles = null
        val runLearned = learnedMounted && learned
        state = try {
            val source = dwCleanFetch(context, repository, original, readableUrl)
            val plates = dwCleanRun(
                source,
                engine,
                evenOut,
                cleanedFile,
                learnedRun = if (runLearned) {
                    { image, cancel ->
                        dwLearnedCleanOutcome(context, image, evenOut && engine.supportsFlatten, cancel) { done, total ->
                            tiles = done to total
                        }
                    }
                } else {
                    null
                },
            )
            photoSize = plates.width to plates.height
            DwCleanState.Ready(plates)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (stopped: CancelledException) {
            throw CancellationException(stopped.message)
        } catch (refusal: DwCleanPhotoRefusal) {
            DwCleanState.Failed(refusal.message ?: CleanPhotoCopy.CLEAN_FAILED)
        } catch (memory: OutOfMemoryError) {
            DwCleanState.Failed(CleanPhotoCopy.NO_MEMORY)
        } catch (failure: Exception) {
            DwCleanState.Failed(failure.userMessage(CleanPhotoCopy.CLEAN_FAILED))
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        DwCleanPhotoPanel(
            state = state,
            saving = saving,
            saveError = saveError,
            showEvenOut = engine.supportsFlatten,
            evenOut = evenOut,
            onEvenOut = { evenOut = it },
            learnedDenoise = if (learnedMounted) {
                {
                    photoSize?.let { (width, height) ->
                        DwLearnedDenoiseOption(
                            width = width,
                            height = height,
                            checked = learned,
                            enabled = !saving && state !is DwCleanState.Working,
                            onChecked = { learned = it },
                        )
                    }
                    val progress = tiles
                    if (learned && state is DwCleanState.Working && progress != null) {
                        DwLearnedTileProgress(progress.first, progress.second)
                    }
                }
            } else {
                null
            },
            onCancel = onDismiss,
            onSave = {
                val ready = state as? DwCleanState.Ready ?: return@DwCleanPhotoPanel
                saving = true
                saveError = null
                scope.launch {
                    runCatching {
                        dwCleanSave(context, repository, original, cleanedFile, ready.plates.derivation)
                    }.onSuccess { saved ->
                        saving = false
                        when (saved) {
                            is DwCleanSaved.Uploaded -> onSaved(saved.copy)
                            is DwCleanSaved.Queued -> onQueued(saved.message)
                        }
                    }.onFailure { failure ->
                        if (failure is CancellationException) throw failure
                        saving = false
                        saveError = failure.userMessage(CleanPhotoCopy.SAVE_FAILED)
                    }
                }
            },
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .padding(16.dp),
        )
    }
}

@Composable
fun DwCleanPhotoPanel(
    state: DwCleanState,
    saving: Boolean,
    saveError: String?,
    showEvenOut: Boolean,
    evenOut: Boolean,
    onEvenOut: (Boolean) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
    learnedDenoise: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.large)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            CleanPhotoCopy.ACTION,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Column(
            modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                DwCleanState.Working -> Box(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FieldCircularProgressIndicator()
                        Text(CleanPhotoCopy.WORKING, color = MaterialTheme.field.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                is DwCleanState.Ready -> DwSketchTraceCompare(
                    photograph = state.plates.before,
                    trace = state.plates.after,
                    tracedWidth = state.plates.width,
                    tracedHeight = state.plates.height,
                    enabled = !saving,
                    labels = DwCompareLabels.CLEAN_PHOTO,
                )
                is DwCleanState.Failed -> DwPanelNote(warning = true, text = state.message)
            }
            if (showEvenOut) {
                AppToggle(
                    label = CleanPhotoCopy.EVEN_OUT_LIGHTING,
                    checked = evenOut,
                    onCheckedChange = onEvenOut,
                    enabled = !saving && state !is DwCleanState.Working,
                )
            }
            learnedDenoise?.invoke()
            Text(CleanPhotoCopy.NOTE, color = MaterialTheme.field.muted, style = MaterialTheme.typography.bodySmall)
            saveError?.let { DwPanelNote(warning = true, text = it) }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                enabled = !saving,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(CleanPhotoCopy.CANCEL) }
            Button(
                onClick = onSave,
                enabled = !saving && state is DwCleanState.Ready,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
            ) { Text(if (saving) CleanPhotoCopy.SAVING else CleanPhotoCopy.SAVE) }
        }
    }
}

private fun dwCleanDir(context: Context): File = File(context.cacheDir, DW_CLEAN_DIR).apply { mkdirs() }

private fun dwCleanTarget(context: Context, original: MediaFileDto): File =
    File(dwCleanDir(context), CleanPhotoCopy.fileName(original, Instant.now()))

private suspend fun dwCleanFetch(
    context: Context,
    repository: WorkshopRepository,
    original: MediaFileDto,
    url: String,
): File = withContext(Dispatchers.IO) {
    val target = File(dwCleanDir(context), "${original.id}.source")
    if (target.isFile && target.length() > 0L) return@withContext target
    val part = File(target.path + ".part")
    val kept = !repository.isOnline(context) && dwCleanFromImageCache(context, url, part)
    if (!kept) {
        try {
            repository.fetchMediaInto(url, part)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (first: Exception) {
            if (!dwCleanFromImageCache(context, url, part)) {
                val fresh = repository.refreshMediaUrl(context, original.id, url) ?: throw first
                repository.fetchMediaInto(fresh, part)
            }
        }
    }
    if (part.length() <= 0L || !part.renameTo(target)) {
        part.delete()
        throw DwCleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    }
    target
}

private fun dwCleanFromImageCache(context: Context, url: String, part: File): Boolean = runCatching {
    val cache = SingletonImageLoader.get(context).diskCache ?: return@runCatching false
    cache.openSnapshot(url)?.use { snapshot ->
        cache.fileSystem.copy(snapshot.data, part.toOkioPath())
        part.length() > 0L
    } ?: false
}.getOrDefault(false)

private suspend fun dwCleanRun(
    source: File,
    engine: CleanPhotoEngine,
    evenOut: Boolean,
    output: File,
    learnedRun: (suspend (RgbaImage, CancellationToken) -> CleanPhotoOutcome)? = null,
): DwCleanPlates = withContext(Dispatchers.Default) {
    val upright = dwCleanDecode(source)
    val width = upright.width
    val height = upright.height
    val (plateWidth, plateHeight) = dwTraceWorkingSize(width, height, DW_CLEAN_PLATE_EDGE)
    val pixels = IntArray(width * height)
    upright.getPixels(pixels, 0, width, 0, 0, width, height)
    val before = dwCleanPlate(upright, plateWidth, plateHeight)
    upright.recycle()
    val cancel = CancellationToken()
    val watch = currentCoroutineContext()[Job]?.invokeOnCompletion { cancel.cancel() }
    val outcome = try {
        val image = RgbaImage(width, height, pixels)
        learnedRun?.invoke(image, cancel) ?: engine.clean(image, evenOut, cancel)
    } finally {
        watch?.dispose()
    }
    val cleaned = Bitmap.createBitmap(outcome.image.pixels, outcome.image.width, outcome.image.height, Bitmap.Config.ARGB_8888)
    try {
        FileOutputStream(output).use { sink ->
            if (!cleaned.compress(Bitmap.CompressFormat.JPEG, engine.jpegQuality, sink)) {
                throw DwCleanPhotoRefusal(CleanPhotoCopy.CLEAN_FAILED)
            }
        }
        DwCleanPlates(
            before = before.asImageBitmap(),
            after = dwCleanPlate(cleaned, plateWidth, plateHeight).asImageBitmap(),
            width = outcome.image.width,
            height = outcome.image.height,
            derivation = outcome.derivation,
        )
    } finally {
        cleaned.recycle()
    }
}

private fun dwCleanPlate(source: Bitmap, width: Int, height: Int): Bitmap =
    if (source.width == width && source.height == height) {
        source.copy(Bitmap.Config.ARGB_8888, false)
    } else {
        Bitmap.createScaledBitmap(source, width, height, true)
    }

private fun dwCleanDecode(source: File): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(source.path, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width < 1 || height < 1) throw DwCleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    if (Resources.decodeRefusal(width, height) != null) throw DwCleanPhotoRefusal(CleanPhotoCopy.TOO_LARGE)
    val runtime = Runtime.getRuntime()
    val spare = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    if (width.toLong() * height.toLong() * 4L * DW_CLEAN_WORKING_COPIES > spare) {
        throw DwCleanPhotoRefusal(CleanPhotoCopy.NO_MEMORY)
    }
    val decoded = BitmapFactory.decodeFile(
        source.path,
        BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
    ) ?: throw DwCleanPhotoRefusal(CleanPhotoCopy.LOAD_FAILED)
    val orientation = runCatching {
        ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    val turn = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> turn.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> turn.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> turn.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { turn.setRotate(90f); turn.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> turn.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { turn.setRotate(-90f); turn.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> turn.setRotate(-90f)
        else -> return decoded
    }
    val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, turn, true)
    if (upright !== decoded) decoded.recycle()
    return upright
}

private suspend fun dwCleanSave(
    context: Context,
    repository: WorkshopRepository,
    original: MediaFileDto,
    cleaned: File,
    derivation: JsonObject,
): DwCleanSaved {
    val online = repository.isOnline(context)
    if (!online || ServerReachability.unreachable.value) {
        return dwCleanQueue(context, repository, original, cleaned, derivation, serverDown = online, signInNeeded = false)
    }
    return try {
        DwCleanSaved.Uploaded(dwCleanUpload(context, repository, original, cleaned, derivation))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        val stillOnline = repository.isOnline(context)
        if (stillOnline && !repository.isConnectionFailure(failure)) throw failure
        dwCleanQueue(
            context, repository, original, cleaned, derivation,
            serverDown = stillOnline && serverDidNotAnswer(failure),
            signInNeeded = sessionExpired(failure),
        )
    }
}

private fun dwCleanUri(context: Context, cleaned: File) =
    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", cleaned)

private suspend fun dwCleanForget(context: Context, original: MediaFileDto, cleaned: File) = withContext(Dispatchers.IO) {
    cleaned.delete()
    File(dwCleanDir(context), "${original.id}.source").delete()
}

private suspend fun dwCleanQueue(
    context: Context,
    repository: WorkshopRepository,
    original: MediaFileDto,
    cleaned: File,
    derivation: JsonObject,
    serverDown: Boolean,
    signInNeeded: Boolean,
): DwCleanSaved {
    val (recordType, recordId) = CleanPhotoCopy.queueTarget(original)
    val queued = repository.queueMediaForSavedRecord(
        context = context,
        recordType = recordType,
        recordId = recordId,
        label = CleanPhotoCopy.COPY_LABEL,
        items = listOf(
            OfflineMediaSpec(
                uri = dwCleanUri(context, cleaned),
                overrideBaseName = Naming.splitExtension(cleaned.name).first,
                processing = emptyList(),
                linkedType = recordType,
                derivedFromId = original.id,
                derivation = derivation,
            )
        ),
    )
    if (queued.queuedFiles == 0) throw DwCleanPhotoRefusal(CleanPhotoCopy.SAVE_FAILED)
    dwCleanForget(context, original, cleaned)
    return DwCleanSaved.Queued(
        offlineSavedMessage(queued, isCorrection = false, serverDown = serverDown, signInNeeded = signInNeeded)
    )
}

private suspend fun dwCleanUpload(
    context: Context,
    repository: WorkshopRepository,
    original: MediaFileDto,
    cleaned: File,
    derivation: JsonObject,
): MediaFileDto {
    val copy = repository.uploadMedia(
        context = context,
        uri = dwCleanUri(context, cleaned),
        linkedRecordType = original.linkedRecordType,
        linkedRecordId = original.linkedRecordId,
        caption = null,
        location = null,
        processingRequests = emptyList(),
        overrideBaseName = Naming.splitExtension(cleaned.name).first,
        derivedFromId = original.id,
        derivation = derivation,
    )
    dwCleanForget(context, original, cleaned)
    return copy
}
