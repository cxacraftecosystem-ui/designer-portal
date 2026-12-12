package com.designprototype.workshop.questionnaire.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.designprototype.workshop.questionnaire.data.QArtisanRecord
import com.designprototype.workshop.questionnaire.data.QuestionnaireCopy
import com.designprototype.workshop.questionnaire.data.QuestionnaireV2
import com.designprototype.workshop.ui.AudioExpand
import com.designprototype.workshop.ui.AudioPlayer
import com.designprototype.workshop.transcript.data.TranscriptUiText
import com.designprototype.workshop.transcript.ui.TranscriptDialog
import com.designprototype.workshop.ui.FieldLinearProgressIndicator
import com.designprototype.workshop.questionnaire.ui.SegmentedChoice
import com.designprototype.workshop.ui.SelectOption
import com.designprototype.workshop.ui.field
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun ArtisanQuestionnaireRecord(
    v2: QuestionnaireV2,
    artisanId: String,
    artisanName: String,
    onContinueWith: (artisanId: String) -> Unit,
    onStartSession: (artisanId: String) -> Unit,
    onOpenSession: (sessionId: String) -> Unit = {},
    onMessage: (String) -> Unit = {},
    focusSection: String? = null
) {
    val wanted = SectionFocus.wanted(focusSection)
    val focus = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var continueFrom by remember { mutableStateOf<com.designprototype.workshop.questionnaire.data.QRecordInstrument?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var record by remember { mutableStateOf<QArtisanRecord?>(null) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf(if (wanted != null) "Q" else "T") }
    var playing by remember { mutableStateOf<Uri?>(null) }
    var expandFor by remember { mutableStateOf<AudioExpand?>(null) }
    var consent by remember { mutableStateOf<String?>("…") }
    var transcriptOf by remember { mutableStateOf<String?>(null) }
    var removed by remember { mutableStateOf<List<com.designprototype.workshop.questionnaire.data.QRecording>>(emptyList()) }
    var showRemoved by remember { mutableStateOf(false) }
    var historyOf by remember { mutableStateOf<Pair<String, String>?>(null) }
    var consentFailed by remember { mutableStateOf(false) }
    var chipFilter by remember { mutableStateOf<com.designprototype.workshop.questionnaire.data.QuestionnaireFilters?>(null) }

    LaunchedEffect(artisanId, attempt) {
        loading = true; failed = false
        runCatching { v2.api.artisanRecord(artisanId) }.onSuccess { record = it }.onFailure { failed = true }
        removed = runCatching { v2.api.removedRecordings(artisanId = artisanId).items }.getOrDefault(emptyList())
        consent = v2.consentState(artisanId)
        loading = false
    }

    ElevatedCard(colors = CardDefaults.elevatedCardColors(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (loading) FieldLinearProgressIndicator(Modifier.fillMaxWidth())
            if (consent == "REFUSED") {
                ConsentQuestion(artisanName, refused = true, onAnswer = { state ->
                    if (state == null) consent = "SKIPPED" else {
                        consent = state; consentFailed = false
                        scope.launch {
                            if (!v2.recordConsent(artisanId, state)) { consentFailed = true; consent = v2.consentState(artisanId) }
                        }
                    }
                })
            }
            if (consentFailed) Text(QuestionnaireCopy.s("error.saveOnPhone"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            when {
                failed -> {
                    Text(QuestionnaireCopy.s("record.error"), style = MaterialTheme.typography.bodyMedium)
                    PromptButtons(listOf(PromptButton(QuestionnaireCopy.s("record.tryAgain"), primary = true) { attempt++ }))
                }
                !loading && (record?.instruments.isNullOrEmpty() || record!!.instruments.all { it.sessions.isEmpty() }) -> {
                    Text(QuestionnaireCopy.s("record.empty"), style = MaterialTheme.typography.bodyMedium)
                    PromptButtons(listOf(PromptButton(QuestionnaireCopy.s("record.startSession"), primary = true) { onStartSession(artisanId) }))
                }
                record != null -> record!!.instruments.forEach { instrument ->
                    Text(instrument.title, style = MaterialTheme.typography.titleMedium)
                    Text(
                        QuestionnaireCopy.recordSummary(instrument.summary.sectionsCovered, instrument.summary.sectionsTotal, instrument.summary.sessions, instrument.summary.repeats),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted
                    )
                    if (instrument.summary.open.isNotEmpty()) Text(QuestionnaireCopy.openSections(instrument.summary.open), style = MaterialTheme.typography.bodySmall)
                    PromptButtons(listOf(
                        PromptButton(QuestionnaireCopy.s("record.exportCsv")) {
                            if (exporting) return@PromptButton
                            exporting = true
                            scope.launch {
                                runCatching { com.designprototype.workshop.questionnaire.data.QuestionnaireExport.saveArtisanRecordCsv(context, v2.api, artisanId, instrument.questionnaireId) }
                                    .onSuccess { onMessage(QuestionnaireCopy.s("csv.saved")) }
                                    .onFailure { onMessage(QuestionnaireCopy.s("csv.failed")) }
                                exporting = false
                            }
                        },
                        PromptButton(QuestionnaireCopy.continueWith(QuestionnaireCopy.firstName(artisanName)), primary = true) {
                            if (latestSession(instrument) != null) continueFrom = instrument else onContinueWith(artisanId)
                        }
                    ))
                    SegmentedChoice(
                        label = "",
                        options = listOf(SelectOption("T", QuestionnaireCopy.s("record.timeline")), SelectOption("Q", QuestionnaireCopy.s("record.byQuestion"))),
                        selectedValue = view
                    ) { view = it }
                    if (view == "T") {
                        ArtisanTimeline.rows(record!!, instrument.questionnaireId, artisanId).forEach { row ->
                            when (row) {
                                is TimelineRow.SessionHead -> Text(row.text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
                                TimelineRow.Uncertain -> Text(QuestionnaireCopy.s("record.uncertain"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.field.muted)
                                is TimelineRow.Take -> Row(Modifier.fillMaxWidth().clickable {
                                    scope.launch { playing = v2.playbackUrl(row.recordingId)?.let(Uri::parse); expandFor = record?.audioExpand(row.recordingId) }
                                }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(row.time ?: "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(44.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(row.text, style = MaterialTheme.typography.bodySmall)
                                        if (row.badges.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            row.badges.forEach { AssistChip(onClick = {}, label = { Text(it, style = MaterialTheme.typography.labelSmall) }) }
                                        }
                                        RecordingChips(chipsOf(record!!, row.recordingId), onChip = { f, label ->
                                            chipFilter = com.designprototype.workshop.questionnaire.data.QuestionnaireFilters().applyChip(f, label)
                                        })
                                    }
                                    row.mediaFileId?.let { id ->
                                        TextButton(onClick = { transcriptOf = id }) { Text(TranscriptUiText.open, style = MaterialTheme.typography.labelSmall) }
                                    }
                                    Text("▶", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    } else {
                        val sections = instrument.document
                        wanted?.takeIf { SectionFocus.missing(sections.map { s -> s.sectionCode }, it) }?.let { absent ->
                            FocusedSection(absent, focus) {
                                Text(QuestionnaireCopy.s("record.sectionEmpty"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted)
                            }
                        }
                        sections.forEach { section ->
                          FocusedSection(section.sectionCode, if (section.sectionCode == wanted) focus else null) {
                            if (SectionFocus.emptyNote(section.sectionCode, wanted, section.questions.any { it.answer?.text?.isNotBlank() == true })) {
                                Text(QuestionnaireCopy.s("record.sectionEmpty"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted)
                            }
                            section.questions.forEach { q ->
                                val badge = when {
                                    q.answer?.attribution == "GROUP_SHARED" -> QuestionnaireCopy.groupAnswer(instrument.rosterOf(q.answer.sourceRecordingId ?: q.primaryRecordingId))
                                    q.answer?.sourceRecordingId != null -> QuestionnaireCopy.s("record.fromRecording")
                                    else -> null
                                }
                                Text(listOfNotNull(q.displayCode, q.answer?.text ?: "—", badge).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                q.answer?.note?.ifBlank { null }?.let { Text(QuestionnaireCopy.s("answer.note") + ": " + it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.field.muted) }
                                q.answer?.id?.ifBlank { null }?.let { answerId ->
                                    androidx.compose.material3.TextButton(onClick = { historyOf = answerId to "${q.displayCode} · ${QuestionnaireCopy.firstName(artisanName)}" }) {
                                        Text(QuestionnaireCopy.s("answer.history"), style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                if (q.otherRecordingIds.isNotEmpty()) Text(
                                    QuestionnaireCopy.moreTakes(q.otherRecordingIds.size) + if (q.accountsDiffer) " · ${QuestionnaireCopy.s("record.accountsDiffer")}" else "",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.field.muted
                                )
                                if (q.recordedUnderEarlierWording) Text(QuestionnaireCopy.s("record.earlierWording"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.field.muted)
                            }
                          }
                        }
                        if (wanted != null) {
                            LaunchedEffect(wanted, instrument.questionnaireId) {
                                kotlinx.coroutines.delay(150)
                                val _ = runCatching { focus.bringIntoView() }
                            }
                        }
                        if (instrument.retired.isNotEmpty()) Text(QuestionnaireCopy.s("record.retired"), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (removed.isNotEmpty()) {
                androidx.compose.material3.TextButton(onClick = { showRemoved = !showRemoved }) { Text(QuestionnaireCopy.showRemoved(removed.size)) }
                if (showRemoved) removed.forEach { r ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            listOfNotNull(ArtisanTimeline.targetsLabel(r.targets), QuestionnaireCopy.minutes(r.durationMs), dayAndTime(r.capturedAt)).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.field.muted, modifier = Modifier.weight(1f)
                        )
                        if (com.designprototype.workshop.ui.LocalMayDelete.current) androidx.compose.material3.TextButton(onClick = {
                            scope.launch {
                                runCatching { v2.api.restoreRecording(r.id) }
                                    .onSuccess { removed = removed.filterNot { it.id == r.id }; attempt++ }
                                    .onFailure { onMessage(it.userSentence()) }
                            }
                        }) { Text(QuestionnaireCopy.s("take.restore")) }
                    }
                }
            }
            playing?.let { AudioPlayer(it, expand = expandFor) }
            transcriptOf?.let { id -> TranscriptDialog(id, audio = null, onDismiss = { transcriptOf = null }) }
        }
    }
    historyOf?.let { (answerId, heading) -> AnswerHistoryDialog(v2, answerId, heading) { historyOf = null } }
    chipFilter?.let { f -> RecordingsDialog(v2, f) { chipFilter = null } }
    continueFrom?.let { instrument ->
        val last = latestSession(instrument)
        if (last == null) { continueFrom = null } else {
            val people = (listOf(artisanId to artisanName) + last.session.participants.map { it.artisanId to it.name }).distinctBy { it.first }
            ContinueWithDialog(
                v2 = v2, title = QuestionnaireCopy.continueWith(QuestionnaireCopy.firstName(artisanName)),
                fromSessionId = last.session.id, people = people, preselected = setOf(artisanId),
                onDismiss = { continueFrom = null },
                onOpened = { session -> continueFrom = null; onOpenSession(session.id) },
                onError = onMessage
            )
        }
    }
}

internal fun latestSession(instrument: com.designprototype.workshop.questionnaire.data.QRecordInstrument): com.designprototype.workshop.questionnaire.data.QRecordSession? =
    instrument.sessions.maxByOrNull { it.session.sessionDate.orEmpty() }

internal fun QArtisanRecord.audioExpand(recordingId: String): AudioExpand? =
    instruments.asSequence().flatMap { it.sessions.asSequence() }.flatMap { (it.recordings + it.uncertain).asSequence() }
        .firstOrNull { it.id == recordingId }?.audioExpand()

internal fun chipsOf(record: QArtisanRecord, recordingId: String): com.designprototype.workshop.questionnaire.data.QChips? =
    record.instruments.asSequence().flatMap { it.sessions.asSequence() }.flatMap { (it.recordings + it.uncertain).asSequence() }
        .firstOrNull { it.id == recordingId }?.chips

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun FocusedSection(code: String, focus: androidx.compose.foundation.relocation.BringIntoViewRequester?, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .let { m ->
                if (focus != null) {
                    m.bringIntoViewRequester(focus)
                        .background(MaterialTheme.colorScheme.primaryContainer, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
                        .padding(8.dp)
                        .testTag("questionnaire.record.focus")
                } else m
            },
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Section $code", style = MaterialTheme.typography.labelLarge)
        content()
    }
}

internal object SectionFocus {
    fun wanted(code: String?): String? = code?.trim()?.takeIf { it.isNotEmpty() && it != "_" }

    fun missing(codes: List<String>, wanted: String?): Boolean = wanted != null && wanted !in codes

    fun emptyNote(code: String, wanted: String?, answered: Boolean): Boolean = wanted != null && code == wanted && !answered
}
