package com.designprototype.workshop.questionnaire.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.designprototype.workshop.questionnaire.data.QuestionnaireCopy
import com.designprototype.workshop.transcript.data.TranscriptUiText
import com.designprototype.workshop.ui.field

data class TakeRow(
    val recordingId: String,
    val position: Int,
    val first: String,
    val second: String,
    val transcript: TranscriptLine?,
    val local: Boolean,
    val removable: Boolean,
    val targetKey: String? = null,
    val chips: com.designprototype.workshop.questionnaire.data.QChips? = null,
    val canMakePrimary: Boolean = false,
    val removed: Boolean = false,
    val canPropose: Boolean = false,
    val mediaFileId: String? = null,
    val localPath: String? = null,
    val durationMs: Long = 0,
    val mediaType: String = "AUDIO"
) {
    fun inPlace(): InPlaceTake? = when {
        removed -> null
        local -> if (localPath == null) null else InPlaceTake(recordingId, recordingId, null, first, second.ifBlank { null }, durationMs, localPath, mediaType)
        mediaFileId != null -> InPlaceTake(recordingId, mediaFileId, recordingId, first, second.ifBlank { null }, durationMs, mediaType = mediaType)
        else -> null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TakeSheet(
    heading: String,
    takes: List<TakeRow>,
    locked: Boolean,
    onRemove: (TakeRow) -> Unit,
    onRecord: () -> Unit,
    onUpload: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: (TakeRow) -> Unit = {},
    onRecordConsent: (TakeRow) -> Unit = {},
    onRestore: (TakeRow) -> Unit = {},
    onMakePrimary: (TakeRow) -> Unit = {},
    onPropose: (TakeRow) -> Unit = {},
    onHistory: (TakeRow) -> Unit = {},
    onTranscript: (TakeRow) -> Unit = {},
    note: String? = null,
    recording: Boolean = false
) {
    var showRemoved by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var full by rememberSaveable { mutableStateOf(false) }
    StopTakesWhenClosed(takes.firstOrNull { it.recordingId == open }?.inPlace()?.mediaKey)
    val live = takes.filterNot { it.removed }
    val removed = takes.filter { it.removed }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded))) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(heading, style = MaterialTheme.typography.titleMedium)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted) }
            live.forEach { t ->
                val take = t.inPlace()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(t.first, style = MaterialTheme.typography.bodyMedium)
                        Text(t.second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted)
                        RecordingChips(t.chips, onChip = QuestionnaireV2Nav::openRecordings)
                        TranscriptStatusLine(
                            t.transcript,
                            onRetry = if (t.local) null else ({ onRetry(t) }),
                            onRecordConsent = if (t.local) null else ({ onRecordConsent(t) })
                        )
                    }
                    if (take != null) IconButton(onClick = { full = false; open = if (open == t.recordingId) null else t.recordingId }) {
                        Icon(if (open == t.recordingId) Icons.Filled.ExpandLess else Icons.Filled.PlayArrow, contentDescription = QuestionnaireCopy.t(if (open == t.recordingId) "collapseTake" else "playTake"))
                    }
                }
                if (take != null && open == t.recordingId) TakePreview(take, heading, full, { full = it }, fullButton = true)
                if (!t.local) {
                    val actions = buildList {
                        if (t.mediaFileId != null) add(PromptButton(TranscriptUiText.open) { onTranscript(t) })
                        if (t.canPropose) add(PromptButton(QuestionnaireCopy.s("take.propose")) { onPropose(t) })
                        if (t.canMakePrimary) add(PromptButton(QuestionnaireCopy.s("take.makePrimary")) { onMakePrimary(t) })
                        add(PromptButton(QuestionnaireCopy.s("take.history")) { onHistory(t) })
                        if (t.removable && !locked) add(PromptButton(QuestionnaireCopy.s("p7r.remove"), destructive = true) { onRemove(t) })
                    }
                    if (actions.isNotEmpty()) PromptButtons(actions)
                }
                HorizontalDivider(color = MaterialTheme.field.hairline)
            }
            if (removed.isNotEmpty()) {
                TextButton(onClick = { showRemoved = !showRemoved }) { Text(QuestionnaireCopy.showRemoved(removed.size)) }
                if (showRemoved) removed.forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(t.first, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.field.muted)
                            Text(QuestionnaireCopy.s("take.removed"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted)
                        }
                        if (t.removable) TextButton(onClick = { onRestore(t) }) { Text(QuestionnaireCopy.s("take.restore")) }
                    }
                }
            }
            if (!locked) {
                PromptButtons(
                    listOfNotNull(
                        PromptButton(QuestionnaireCopy.s("workspace.recordTake"), primary = true, onClick = onRecord),
                        if (recording) null else PromptButton(QuestionnaireCopy.s("workspace.uploadFile"), onClick = onUpload)
                    )
                )
            }
        }
    }
}
