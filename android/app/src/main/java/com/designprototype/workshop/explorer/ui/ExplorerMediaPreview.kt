package com.designprototype.workshop.explorer.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.designprototype.workshop.explorer.data.ExplorerAudio
import com.designprototype.workshop.explorer.data.ExplorerAudioLines
import com.designprototype.workshop.explorer.data.ExplorerBytes
import com.designprototype.workshop.explorer.data.ExplorerDownloads
import com.designprototype.workshop.explorer.data.ExplorerEntry
import com.designprototype.workshop.explorer.data.ExplorerPaths
import com.designprototype.workshop.transcript.data.CopyTrack
import com.designprototype.workshop.transcript.data.Transcript
import com.designprototype.workshop.transcript.data.TranscriptNames
import com.designprototype.workshop.transcript.portal.TranscriptPortal
import com.designprototype.workshop.transcript.ui.TranscriptVideoSurface
import com.designprototype.workshop.transcript.ui.rememberTranscriptPlayback
import com.designprototype.workshop.transcript.ui.shareDir
import com.designprototype.workshop.transcript.ui.shareFiles
import com.designprototype.workshop.transcript.ui.speakerColor
import com.designprototype.workshop.ui.FieldCircularProgressIndicator
import com.designprototype.workshop.ui.field
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class PreviewTab { TRANSCRIPT, ENGLISH, DETAILS }

private sealed interface TranscriptState {
    data object Loading : TranscriptState
    data object None : TranscriptState
    data class Ready(val view: Transcript) : TranscriptState
}

internal fun playable(entry: ExplorerEntry): Boolean =
    entry.mediaType in setOf("VIDEO", "AUDIO", "IMAGE") && (entry.mediaId != null || !entry.url.isNullOrBlank())

interface ExplorerMediaLoader {
    suspend fun source(entry: ExplorerEntry): String?
    suspend fun transcript(mediaId: String): Transcript?
}

@Composable
internal fun ExplorerMediaDialog(
    entries: List<ExplorerEntry>,
    start: Int,
    startSeconds: Double = 0.0,
    total: Int = entries.size,
    onSave: ((ExplorerEntry) -> Unit)?,
    onDismiss: () -> Unit,
    find: String = "",
    onOpenRecord: ((ExplorerEntry) -> Unit)? = null,
    knownDurationMs: Long? = null,
    positioned: Boolean = true,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ExplorerMediaContent(entries, start, startSeconds, total, onSave, onDismiss, Modifier.safeDrawingPadding(), find = find, onOpenRecord = onOpenRecord, knownDurationMs = knownDurationMs, positioned = positioned)
    }
}

internal fun videoFrame(maxWidth: Float, maxHeight: Float, aspect: Float?): Pair<Float, Float> {
    val ratio = aspect?.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    val height = minOf(maxWidth / ratio, maxHeight)
    return (height * ratio) to height
}

@Composable
internal fun ExplorerMediaContent(
    entries: List<ExplorerEntry>,
    start: Int,
    startSeconds: Double = 0.0,
    total: Int = entries.size,
    onSave: ((ExplorerEntry) -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    loader: ExplorerMediaLoader? = null,
    find: String = "",
    onOpenRecord: ((ExplorerEntry) -> Unit)? = null,
    knownDurationMs: Long? = null,
    positioned: Boolean = true,
    embedded: Boolean = false,
    noTranscript: String = ExplorerUiText.noTranscript,
) {
    var index by rememberSaveable { mutableStateOf(start.coerceIn(0, (entries.size - 1).coerceAtLeast(0))) }
    val entry = entries.getOrNull(index) ?: return
    Surface(Modifier.fillMaxSize().testTag("explorer.preview.media"), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().then(modifier), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.fillMaxHeight().widthIn(max = 760.dp).fillMaxWidth()) {
                MediaPane(
                    entry = entry,
                    position = if (positioned) ExplorerUiText.positionOf(entries.indexOf(entry) + 1, maxOf(total, entries.size)) else null,
                    knownDurationMs = if (index == start) knownDurationMs else null,
                    startSeconds = if (index == start) startSeconds else 0.0,
                    onSave = onSave?.let { save -> { save(entry) } },
                    onDismiss = onDismiss,
                    canPrevious = index > 0,
                    canNext = index < entries.lastIndex,
                    onPrevious = { if (index > 0) index-- },
                    onNext = { if (index < entries.lastIndex) index++ },
                    loader = loader,
                    find = if (index == start) find else "",
                    onOpenRecord = onOpenRecord?.takeIf { entry.mediaId != null }?.let { open -> { open(entry) } },
                    embedded = embedded,
                    noTranscript = noTranscript,
                )
            }
        }
    }
}

@Composable
private fun ColumnScope.MediaPane(
    entry: ExplorerEntry,
    position: String?,
    knownDurationMs: Long?,
    startSeconds: Double,
    onSave: (() -> Unit)?,
    onDismiss: () -> Unit,
    canPrevious: Boolean,
    canNext: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    loader: ExplorerMediaLoader? = null,
    find: String = "",
    onOpenRecord: (() -> Unit)? = null,
    embedded: Boolean = false,
    noTranscript: String = ExplorerUiText.noTranscript,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val url by produceState<String?>(initialValue = null, entry.key) {
        value = if (loader != null) loader.source(entry) else withContext(Dispatchers.IO) {
            ExplorerPaths.preview(entry)?.let { ExplorerDownloads.resolveSigned(context, it) } ?: entry.url?.takeIf { it.isNotBlank() }
        }
    }
    val transcript by produceState<TranscriptState>(initialValue = TranscriptState.Loading, entry.key) {
        val id = entry.mediaId
        value = if (id == null || !entry.transcriptAvailable) {
            TranscriptState.None
        } else {
            try {
                (if (loader != null) loader.transcript(id) else withContext(Dispatchers.IO) { TranscriptPortal.repository(context)?.load(id)?.view })
                    ?.takeIf { it.turns.isNotEmpty() }?.let { TranscriptState.Ready(it) } ?: TranscriptState.None
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                TranscriptState.None
            }
        }
    }
    var tab by rememberSaveable(entry.key) { mutableStateOf(PreviewTab.TRANSCRIPT) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var exporting by remember(entry.key) { mutableStateOf(false) }

    val ready = transcript as? TranscriptState.Ready
    val turns = remember(ready) { ready?.view?.turns?.sortedBy { it.startMs }.orEmpty() }
    val mediaId = entry.mediaId
    val audioType = entry.mediaType == "AUDIO"
    val title = if (audioType) ExplorerNames.pretty(entry.name) else ExplorerNames.base(entry.name)
    val length = if (audioType) (ready?.view?.durationMs?.takeIf { it > 0 } ?: knownDurationMs ?: 0L).takeIf { it > 0 }?.let { ExplorerAudioLines.clock(it) } else null
    val meta = listOfNotNull(entry.mediaType?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "File", ExplorerBytes.format(entry.sizeBytes), length, position).joinToString(" · ")

    if (!embedded) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onDismiss)
                .semantics { contentDescription = ExplorerUiText.close }.testTag("explorer.preview.close"),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(20.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onOpenRecord != null) {
            Box(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, MaterialTheme.field.hairline, RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onOpenRecord).padding(horizontal = 12.dp).testTag("explorer.preview.record"),
                contentAlignment = Alignment.Center,
            ) { Text(ExplorerUiText.openRecord, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface) }
        }
        if (onSave != null) {
            Box(
                Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary)
                    .clickable(role = Role.Button, onClick = onSave).padding(horizontal = 14.dp).testTag("explorer.preview.save"),
                contentAlignment = Alignment.Center,
            ) { Text(ExplorerUiText.save, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimary) }
        }
    }

    val bottomBar: @Composable () -> Unit = {
        if (!embedded) NavBar(
            canPrevious, canNext, onPrevious, onNext,
            onDocx = if (ready != null && mediaId != null && !exporting) ({
                exporting = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.IO) {
                            val got = TranscriptPortal.backend(context).download(mediaId, "docx", CopyTrack.BOTH)
                            File(shareDir(context), got.name ?: TranscriptNames.fileName(TranscriptNames.whatFor("docx"), "docx")).also { it.writeBytes(got.bytes) }
                        }
                    }.onSuccess { shareFiles(context, listOf(it), null) }
                    exporting = false
                }
            }) else null,
            onShare = if (ready != null) ({
                val text = turns.joinToString("\n") { "[${ExplorerUiText.clock(it.startMs / 1000.0)}] ${it.speakerName}: ${it.text}" }
                val send = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, entry.name); putExtra(Intent.EXTRA_TEXT, text) }
                val _ = runCatching { context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) else null,
        )
    }
    val source = url
    if (entry.mediaType == "IMAGE") {
        Box(Modifier.fillMaxWidth().weight(1f).padding(16.dp), contentAlignment = Alignment.Center) {
            if (source == null) FieldCircularProgressIndicator() else coil3.compose.AsyncImage(model = source, contentDescription = entry.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        }
        if (!embedded) NavBar(canPrevious, canNext, onPrevious, onNext, null, null)
        return
    }
    if (audioType) {
        if (transcript is TranscriptState.Loading) {
            Box(Modifier.fillMaxWidth().weight(1f)) { LoadingLine(ExplorerUiText.loadingTranscript) }
        } else {
            AudioPane(entry, ready?.view, startSeconds, find, noTranscript)
        }
        bottomBar()
        return
    }
    val playback = rememberTranscriptPlayback(source?.let { Uri.parse(it) })
    LaunchedEffect(entry.key) { if (ExplorerAudio.state.value.playing) ExplorerAudio.toggle() }
    LaunchedEffect(playback, startSeconds) {
        if (startSeconds > 0 && playback.available) playback.seek(startSeconds, play = true)
    }
    var started by remember(entry.key) { mutableStateOf(false) }
    LaunchedEffect(playback.playing) { if (playback.playing) started = true }
    val positionMs = (playback.positionSeconds * 1000).toLong()
    val active = turns.indexOfLast { it.startMs <= positionMs }.takeIf { it >= 0 && positionMs < turns[it].endMs + 1_500 }
    val duration = playback.durationSeconds.takeIf { it > 0 } ?: ((ready?.view?.durationMs ?: 0L) / 1000.0)
    val english = tab == PreviewTab.ENGLISH

    val stageCap = (LocalConfiguration.current.screenHeightDp * 0.45f).coerceAtLeast(219f)
    BoxWithConstraints(Modifier.fillMaxWidth().background(Color(0xFF12101C)).testTag("explorer.preview.stage")) {
        val (frameWidth, frameHeight) = videoFrame(maxWidth.value, stageCap, playback.videoAspect)
        Box(Modifier.fillMaxWidth().height(frameHeight.dp))
        if (source != null) TranscriptVideoSurface(playback, Modifier.align(Alignment.Center).size(frameWidth.dp, frameHeight.dp).testTag("explorer.preview.frame"))
        if (!started) Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(0xFF4B3A2E), Color(0xFF1A1520)))))
        val failure = playback.error
        if (failure != null) {
            VideoPlaybackError(
                message = failure,
                onRetry = playback::retry,
                onOpenElsewhere = source?.let { link -> { openVideoElsewhere(context, link) } },
                onDownload = onSave,
                modifier = Modifier.matchParentSize(),
            )
        } else if (!playback.playing) {
            Box(
                Modifier.align(Alignment.Center).size(60.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.18f))
                    .clickable(enabled = playback.available, role = Role.Button, onClick = playback::toggle)
                    .semantics { contentDescription = ExplorerUiText.play }.testTag("explorer.preview.play"),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(26.dp)) }
        } else {
            Box(Modifier.matchParentSize().clickable(role = Role.Button, onClick = playback::toggle).semantics { contentDescription = ExplorerUiText.pause }.testTag("explorer.preview.pause"))
        }
        active?.let { i ->
            val line = if (english) turns[i].translation.text?.ifBlank { null } ?: turns[i].text else turns[i].text
            Text(
                line,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFF2F0F9),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 34.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp)).background(Color(0xC712101C)).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(ExplorerUiText.clock(playback.positionSeconds), style = MaterialTheme.typography.labelSmall, color = Color(0xFFCFCBE0))
            val fraction = if (duration > 0) (playback.positionSeconds / duration).toFloat().coerceIn(0f, 1f) else 0f
            Box(
                Modifier.weight(1f).height(16.dp).pointerInput(duration) {
                    detectTapGestures { offset -> if (duration > 0) playback.seek((offset.x / size.width).coerceIn(0f, 1f) * duration, play = playback.playing) }
                }.testTag("explorer.preview.seek"),
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color(0xFF3A3651)))
                Box(Modifier.fillMaxWidth(fraction).height(4.dp).clip(CircleShape).background(Color(0xFFC090F5)))
            }
            Text(ExplorerUiText.clock(duration), style = MaterialTheme.typography.labelSmall, color = Color(0xFFCFCBE0))
        }
    }

    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SegmentTabs(
            listOf(PreviewTab.TRANSCRIPT to ExplorerUiText.transcriptTab, PreviewTab.ENGLISH to ExplorerUiText.englishTab, PreviewTab.DETAILS to ExplorerUiText.detailsTab),
            tab,
            "explorer.preview.tab",
        ) { tab = it }
        if (ready != null && tab != PreviewTab.DETAILS) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ready.view.speakers.take(4).forEach { s ->
                    Box(Modifier.size(10.dp).background(speakerColor(s.colorKey), CircleShape))
                    Text(s.name?.ifBlank { null } ?: s.label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                ExplorerTickText(
                    if (follow) ExplorerUiText.followsVideo else ExplorerUiText.follow,
                    ticked = follow,
                    fontWeight = FontWeight.SemiBold,
                    color = if (follow) (if (MaterialTheme.field.isDark) AudioColors.followDark else AudioColors.follow) else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clickable(role = Role.Switch) { follow = !follow }.padding(vertical = 6.dp).testTag("explorer.preview.follow"),
                )
            }
        }
    }
    Box(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 8.dp)) {
        when {
            tab == PreviewTab.DETAILS -> Box(Modifier.padding(horizontal = 8.dp)) { Details(entry, ready?.view) }
            transcript is TranscriptState.Loading -> LoadingLine(ExplorerUiText.loadingTranscript)
            ready == null -> HintLine(noTranscript)
            else -> {
                val list = rememberLazyListState()
                LaunchedEffect(active, follow) {
                    if (follow && active != null) { val _ = runCatching { list.animateScrollToItem((active - 1).coerceAtLeast(0)) } }
                }
                val (markBg, onMark) = explorerMark()
                LazyColumn(state = list, modifier = Modifier.fillMaxSize().testTag("explorer.preview.segments"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    itemsIndexed(turns, key = { _, t -> t.id }) { i, turn ->
                        val who = ready.view.speakers.firstOrNull { it.speakerKey == turn.speakerKey }
                        val text = if (english) turn.translation.text?.ifBlank { null } ?: ExplorerUiText.noEnglish else turn.text
                        Segment(
                            clock = ExplorerUiText.clock(turn.startMs / 1000.0),
                            speaker = turn.speakerName.ifBlank { who?.name ?: who?.label.orEmpty() },
                            speakerColor = speakerColor(turn.colorKey ?: who?.colorKey),
                            text = audioHighlight(text, find, markBg, onMark),
                            current = i == active,
                            markBg = markBg,
                            large = false,
                            onClick = { playback.seek(turn.startMs / 1000.0, play = true) },
                        )
                    }
                }
            }
        }
    }
    bottomBar()
}

internal fun openVideoElsewhere(context: android.content.Context, link: String) {
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(link), "video/*").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(Intent.createChooser(view, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { android.widget.Toast.makeText(context, ExplorerUiText.noPlayerApp, android.widget.Toast.LENGTH_LONG).show() }
}

@Composable
internal fun VideoPlaybackError(
    message: String,
    onRetry: () -> Unit,
    onOpenElsewhere: (() -> Unit)?,
    onDownload: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier.background(Color(0xE612101C)).padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("explorer.preview.error"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = Color(0xFFF2F0F9), textAlign = TextAlign.Center)
        Box(
            Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                .clickable(role = Role.Button, onClick = onRetry).padding(horizontal = 18.dp).testTag("explorer.preview.error.retry"),
            contentAlignment = Alignment.Center,
        ) { Text(ExplorerUiText.retry, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = Color(0xFF12101C)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            onOpenElsewhere?.let { open ->
                Box(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = open).padding(horizontal = 14.dp).testTag("explorer.preview.error.open"),
                    contentAlignment = Alignment.Center,
                ) { Text(ExplorerUiText.openElsewhere, style = MaterialTheme.typography.labelLarge, color = Color.White) }
            }
            onDownload?.let { download ->
                Box(
                    Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClick = download).padding(horizontal = 14.dp).testTag("explorer.preview.error.download"),
                    contentAlignment = Alignment.Center,
                ) { Text(ExplorerUiText.download, style = MaterialTheme.typography.labelLarge, color = Color.White) }
            }
        }
    }
}

@Composable
private fun Details(entry: ExplorerEntry, view: Transcript?) {
    val rows = listOfNotNull(
        "Name" to entry.name,
        "Type" to fileMeta(entry),
        ExplorerBytes.format(entry.sizeBytes)?.let { "Size" to it },
        view?.durationMs?.let { "Length" to ExplorerUiText.clock(it / 1000.0) },
        view?.languages?.takeIf { it.isNotEmpty() }?.let { l -> "Languages" to l.joinToString(", ") { it.label.ifBlank { it.code } } },
        view?.speakers?.takeIf { it.isNotEmpty() }?.let { s -> "Speakers" to s.joinToString(", ") { it.name?.ifBlank { null } ?: it.label } },
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).testTag("explorer.preview.details"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { (k, v) ->
            Column {
                Text(k, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun NavBar(canPrevious: Boolean, canNext: Boolean, onPrevious: () -> Unit, onNext: () -> Unit, onDocx: (() -> Unit)?, onShare: (() -> Unit)?) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.field.hairline))
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SquareButton(ExplorerUiText.previous, "‹", canPrevious, "explorer.preview.previous", onPrevious)
        if (onDocx != null) BarButton(ExplorerUiText.transcriptDocx, "explorer.preview.docx", onDocx) else Spacer(Modifier.weight(1f))
        if (onShare != null) BarButton(ExplorerUiText.share, "explorer.preview.share", onShare)
        SquareButton(ExplorerUiText.next, "›", canNext, "explorer.preview.next", onNext)
    }
}

@Composable
private fun RowScope.BarButton(label: String, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.field.hairline, RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp).testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center) }
}

@Composable
private fun SquareButton(description: String, glyph: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.field.hairline, RoundedCornerShape(12.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Text(glyph, style = MaterialTheme.typography.titleLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)) }
}
