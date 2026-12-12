package com.designprototype.workshop.ui.designworkshop

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.designprototype.workshop.BuildConfig
import com.designprototype.workshop.data.ApiClient
import com.designprototype.workshop.data.CleanPhotoCopy
import com.designprototype.workshop.data.CleanPhotoEngines
import com.designprototype.workshop.data.CleanPhotoOutcome
import com.designprototype.workshop.data.DW_IMAGE_MODELS
import com.designprototype.workshop.data.DW_IMAGE_MODEL_NAFNET
import com.designprototype.workshop.data.DW_IMAGE_MODEL_TEED
import com.designprototype.workshop.data.DwImageModel
import com.designprototype.workshop.data.DwImageModelInstallOutcome
import com.designprototype.workshop.data.DwImageModelStore
import com.designprototype.workshop.data.DwLearnedStep
import com.designprototype.workshop.data.DwModelArtifactEndpointApi
import com.designprototype.workshop.data.TokenStore
import com.designprototype.workshop.data.dwBytesLabel
import com.designprototype.workshop.data.dwImageModelRoot
import com.designprototype.workshop.data.dwLearnedDenoiseStep
import com.designprototype.workshop.data.dwLearnedDownloadLine
import com.designprototype.workshop.data.dwLearnedEdgesShouldLoad
import com.designprototype.workshop.data.dwLearnedOfferedIds
import com.designprototype.workshop.data.dwLearnedProgress
import com.designprototype.workshop.data.dwLearnedStep
import com.designprototype.workshop.data.dwLearnedTileLine
import com.designprototype.workshop.data.dwProbeDevice
import com.designprototype.workshop.ui.ActionRow
import com.designprototype.workshop.ui.AppToggle
import com.designprototype.workshop.ui.FieldLinearProgressIndicator
import com.designprototype.workshop.ui.Text
import com.designprototype.workshop.ui.field
import com.offlinetracer.imaging.LearnedSpec
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import com.offlinetracer.models.LearnedCleanPhotoResult
import com.offlinetracer.models.LearnedEdges
import com.offlinetracer.models.OrtRunner
import com.offlinetracer.pipeline.CancellationToken
import com.offlinetracer.pipeline.CleanPhotoOptions
import com.offlinetracer.pipeline.Spec
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient

private const val DW_LEARNED_PREFS = "dw-learned-models"

private const val DW_LEARNED_OFFERED_KEY = "offered"

@Immutable
internal data class DwTraceLearned(
    val step: DwLearnedStep,
    val bytes: Long,
    val received: Long = 0L,
    val failed: Boolean = false,
    val onTap: () -> Unit = {},
)

internal fun dwLearnedEdgePatch(): Map<String, DwTraceValue> = mapOf(
    "edge.engine" to DwTraceValue.Choice(LearnedSpec.EDGE_OPTION),
    "edge.modelId" to DwTraceValue.Choice(LearnedSpec.EDGE_MODEL_ID),
)

internal fun dwLearnedEdgeChipLabel(learned: DwTraceLearned): String =
    if (learned.step == DwLearnedStep.DOWNLOAD) {
        "$DW_LEARNED_EDGE_CHOICE · ${dwBytesLabel(learned.bytes)}"
    } else {
        DW_LEARNED_EDGE_CHOICE
    }

internal val DW_LEARNED_EDGE_CHOICE: String =
    Spec.ENUM_OPTIONS["EdgeEngine"].orEmpty().firstOrNull { it.value == LearnedSpec.EDGE_OPTION }?.label ?: LearnedSpec.EDGE_LABEL

internal fun dwLearnedDenoiseEstimate(probe: DenoiseProbe): String =
    "About ${ceil(probe.estimateMs / 1000.0).toLong().coerceAtLeast(1L)} s for this photo"

internal object DwLearnedModelHub {
    var offeredIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var installedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    var downloadingId by mutableStateOf<String?>(null)
        private set

    var receivedBytes by mutableLongStateOf(0L)
        private set

    var failedId by mutableStateOf<String?>(null)
        private set

    private val lock = Mutex()

    private var denoise: OrtRunner? = null

    private var http: OkHttpClient? = null

    private fun client(context: Context): OkHttpClient = http ?: OkHttpClient.Builder()
        .retryOnConnectionFailure(true)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.MINUTES)
        .addInterceptor(
            Interceptor { chain ->
                val token = TokenStore(context).getToken()
                val request = if (token.isNullOrBlank()) {
                    chain.request()
                } else {
                    chain.request().newBuilder().header("Authorization", "Bearer $token").build()
                }
                chain.proceed(request)
            },
        )
        .build()
        .also { http = it }

    private fun store(context: Context): DwImageModelStore = DwImageModelStore(dwImageModelRoot(context))

    suspend fun refresh(context: Context) {
        val app = context.applicationContext
        lock.withLock {
            val listing = try {
                ApiClient.retrofit(TokenStore(app)).create(DwModelArtifactEndpointApi::class.java).modelArtifacts()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                null
            }
            val prefs = app.getSharedPreferences(DW_LEARNED_PREFS, Context.MODE_PRIVATE)
            val remembered = prefs.getStringSet(DW_LEARNED_OFFERED_KEY, emptySet()).orEmpty()
            val measurement = withContext(Dispatchers.IO) { dwProbeDevice(app) }
            val offered = dwLearnedOfferedIds(listing, remembered, measurement, installedIds)
            if (listing != null) prefs.edit().putStringSet(DW_LEARNED_OFFERED_KEY, offered).apply()
            val known = installedIds
            val installed = withContext(Dispatchers.IO) {
                DW_IMAGE_MODELS
                    .filter { it.artifactId in offered }
                    .filter { it.artifactId in known || store(app).verifyInstalled(it) }
                    .map { it.artifactId }
                    .toSet()
            }
            offeredIds = offered
            installedIds = installed
            syncEdges(app)
            if (DW_IMAGE_MODEL_NAFNET.artifactId !in installed) closeDenoise()
        }
    }

    private suspend fun syncEdges(app: Context) {
        val id = DW_IMAGE_MODEL_TEED.artifactId
        if (!dwLearnedEdgesShouldLoad(id in offeredIds, id in installedIds)) {
            LearnedEdges.unload()
            return
        }
        if (LearnedEdges.loaded) return
        val loaded = withContext(Dispatchers.IO) {
            runCatching { LearnedEdges.load(store(app).fileFor(DW_IMAGE_MODEL_TEED).readBytes()) }.isSuccess
        }
        if (!loaded) installedIds = installedIds - id
    }

    suspend fun download(context: Context, model: DwImageModel): Boolean {
        val app = context.applicationContext
        if (downloadingId != null || model.artifactId !in offeredIds) return false
        downloadingId = model.artifactId
        failedId = null
        receivedBytes = 0L
        val ok = try {
            withContext(Dispatchers.IO) {
                val modelStore = store(app)
                val already = modelStore.partialBytes(model)
                receivedBytes = already
                modelStore.install(client(app), BuildConfig.DEFAULT_API_BASE_URL, model) { moved ->
                    receivedBytes = (already + moved).coerceAtMost(model.file.bytes)
                } != DwImageModelInstallOutcome.DIGEST_MISMATCH
            }
        } catch (cancelled: CancellationException) {
            downloadingId = null
            throw cancelled
        } catch (failure: Throwable) {
            false
        }
        downloadingId = null
        if (!ok) {
            failedId = model.artifactId
            return false
        }
        lock.withLock {
            installedIds = installedIds + model.artifactId
            syncEdges(app)
        }
        return model.artifactId in installedIds
    }

    suspend fun openDenoise(context: Context): OrtRunner? {
        val app = context.applicationContext
        return lock.withLock {
            val id = DW_IMAGE_MODEL_NAFNET.artifactId
            denoise ?: if (id in offeredIds && id in installedIds) {
                withContext(Dispatchers.IO) {
                    runCatching { OrtRunner.nafnet(store(app).fileFor(DW_IMAGE_MODEL_NAFNET).readBytes()) }.getOrNull()
                }.also { denoise = it }
            } else {
                null
            }
        }
    }

    suspend fun probeDenoise(context: Context, width: Int, height: Int): DenoiseProbe? {
        val runner = openDenoise(context) ?: return null
        return withContext(Dispatchers.Default) {
            runCatching { LearnedCleanPhoto.probe(width, height, runner) }.getOrNull()
        }
    }

    fun closeDenoise() {
        val opened = denoise
        denoise = null
        opened?.close()
    }
}

@Composable
internal fun rememberDwLearnedEdges(onReady: () -> Unit): DwTraceLearned? {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { DwLearnedModelHub.refresh(context) }
    val hub = DwLearnedModelHub
    val model = DW_IMAGE_MODEL_TEED
    val downloading = hub.downloadingId == model.artifactId
    val step = dwLearnedStep(
        offered = model.artifactId in hub.offeredIds,
        installed = model.artifactId in hub.installedIds,
        downloading = downloading,
    ) ?: return null
    return DwTraceLearned(
        step = step,
        bytes = model.file.bytes,
        received = if (downloading) hub.receivedBytes else 0L,
        failed = hub.failedId == model.artifactId,
        onTap = {
            when (step) {
                DwLearnedStep.READY -> onReady()
                DwLearnedStep.DOWNLOAD -> scope.launch { if (hub.download(context, model)) onReady() }
                DwLearnedStep.DOWNLOADING -> Unit
            }
        },
    )
}

@Composable
internal fun DwLearnedDownloadProgress(received: Long, total: Long) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FieldLinearProgressIndicator(
            progress = { dwLearnedProgress(received, total) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Downloading · ${dwLearnedDownloadLine(received, total)}",
            color = MaterialTheme.field.body,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun DwLearnedRetryLine() {
    Text(
        "The download stopped. Tap to try again.",
        color = MaterialTheme.field.warning,
        style = MaterialTheme.typography.bodySmall,
        lineHeight = 16.sp,
    )
}

@Composable
internal fun DwLearnedTileProgress(done: Int, total: Int) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        FieldLinearProgressIndicator(
            progress = { if (total <= 0) 0f else (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "${LearnedSpec.DENOISE_LABEL} · ${dwLearnedTileLine(done, total)}",
            color = MaterialTheme.field.body,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun DwLearnedDenoiseRow(
    learned: DwTraceLearned,
    probe: DenoiseProbe?,
    checked: Boolean,
    enabled: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (learned.step) {
            DwLearnedStep.READY -> AppToggle(
                label = LearnedSpec.DENOISE_LABEL,
                checked = checked,
                onCheckedChange = onChecked,
                enabled = enabled,
                description = probe?.let { dwLearnedDenoiseEstimate(it) },
            )

            DwLearnedStep.DOWNLOAD -> {
                ActionRow {
                    OutlinedButton(
                        onClick = learned.onTap,
                        enabled = enabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            "${LearnedSpec.DENOISE_LABEL} · ${dwBytesLabel(learned.bytes)}",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                if (learned.failed) DwLearnedRetryLine()
            }

            DwLearnedStep.DOWNLOADING -> {
                Text(
                    LearnedSpec.DENOISE_LABEL,
                    color = MaterialTheme.field.body,
                    style = MaterialTheme.typography.bodyMedium,
                )
                DwLearnedDownloadProgress(learned.received, learned.bytes)
            }
        }
    }
}

@Composable
internal fun DwLearnedDenoiseOption(
    width: Int,
    height: Int,
    checked: Boolean,
    enabled: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { DwLearnedModelHub.refresh(context) }
    val hub = DwLearnedModelHub
    val model = DW_IMAGE_MODEL_NAFNET
    val offered = model.artifactId in hub.offeredIds
    val installed = model.artifactId in hub.installedIds
    val downloading = hub.downloadingId == model.artifactId
    val probe by produceState<DenoiseProbe?>(null, width, height, offered, installed) {
        value = if (offered && installed) hub.probeDenoise(context, width, height) else null
    }
    val step = dwLearnedDenoiseStep(offered, installed, downloading, probe) ?: return
    DwLearnedDenoiseRow(
        learned = DwTraceLearned(
            step = step,
            bytes = model.file.bytes,
            received = if (downloading) hub.receivedBytes else 0L,
            failed = hub.failedId == model.artifactId,
            onTap = { scope.launch { hub.download(context, model) } },
        ),
        probe = probe,
        checked = checked,
        enabled = enabled,
        onChecked = onChecked,
    )
}

internal suspend fun dwLearnedCleanOutcome(
    context: Context,
    image: RgbaImage,
    evenOutLighting: Boolean,
    cancel: CancellationToken,
    onTile: (Int, Int) -> Unit,
): CleanPhotoOutcome {
    val result = dwLearnedCleanRun(context, image, evenOutLighting, cancel, onTile)
    return CleanPhotoOutcome(
        result.image,
        CleanPhotoCopy.learnedDerivation(CleanPhotoEngines.derivationOf(result.report), result.learnedDenoise?.toJson()),
    )
}

internal suspend fun dwLearnedCleanRun(
    context: Context,
    image: RgbaImage,
    evenOutLighting: Boolean,
    cancel: CancellationToken,
    onTile: (Int, Int) -> Unit,
): LearnedCleanPhotoResult {
    val runner = DwLearnedModelHub.openDenoise(context)
    return withContext(Dispatchers.Default) {
        LearnedCleanPhoto.run(image, runner, CleanPhotoOptions(evenLighting = evenOutLighting), cancel, onTile)
    }
}
