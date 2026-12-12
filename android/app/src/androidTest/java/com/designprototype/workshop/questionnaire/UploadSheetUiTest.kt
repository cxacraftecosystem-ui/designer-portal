package com.designprototype.workshop.questionnaire

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.designprototype.workshop.questionnaire.ui.AttachKind
import com.designprototype.workshop.questionnaire.ui.PickedFile
import com.designprototype.workshop.questionnaire.ui.SectionChoice
import com.designprototype.workshop.questionnaire.ui.UploadDuplicate
import com.designprototype.workshop.questionnaire.ui.UploadPlan
import com.designprototype.workshop.questionnaire.ui.UploadRow
import com.designprototype.workshop.questionnaire.ui.UploadSheet
import com.designprototype.workshop.ui.SelectOption
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class UploadSheetUiTest {
    @get:Rule
    val compose = createComposeRule()

    @QFeature("Q4")
    @Test fun aDuplicateIsFlaggedAndSkippedAndTheButtonCountsOnlyWhatUploads() {
        val part1 = PickedFile("/x/a.m4a", "sha1", 10, "audio/mp4", "m4a", Instant.parse("2026-11-14T10:42:00Z"), 2_530_000, name = "Meera_part1.m4a")
        val part2 = PickedFile("/x/b.m4a", "sha2", 10, "audio/mp4", "m4a", Instant.parse("2026-11-14T11:31:00Z"), 1_083_000, name = "Meera_part2.m4a")
        var uploaded = 0
        var attach by mutableStateOf(AttachKind.SECTION)
        var chosen by mutableStateOf(setOf("secE"))
        compose.setContent {
            MaterialTheme {
                val rows = remember { mutableStateListOf(UploadRow(part1), UploadRow(part2, UploadDuplicate.OnServer(LocalDate.parse("2026-11-14")))) }
                UploadSheet(
                    rows = rows, checking = false, attach = attach,
                    sections = listOf(SectionChoice("secE", "E", "Process of making and workflow")), chosenSections = chosen,
                    questionOptions = listOf(SelectOption("l1", "E1 · Process?")), questionId = null, sessionDate = LocalDate.parse("2026-11-14"),
                    onAttach = { attach = it }, onSections = { chosen = it }, onQuestion = {}, onChoose = {}, onRemove = { rows.remove(it) },
                    onUpload = { uploaded = UploadPlan.uploading(rows).size }, onDismiss = {}
                )
            }
        }
        compose.onNodeWithText("Upload recordings").assertIsDisplayed()
        compose.onNodeWithText("Meera_part1.m4a").assertIsDisplayed()
        compose.onNodeWithText("42:10 · recorded 14\u00A0Nov,\u00A04:12\u00A0pm").assertIsDisplayed()
        compose.onNodeWithText("Already uploaded on 14 Nov").assertIsDisplayed()
        compose.onNodeWithText("Sections").assertIsDisplayed()
        compose.onNodeWithText("Counts for all questions in E").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Upload 1 file").assertIsDisplayed()
        compose.onNodeWithTag("questionnaire.upload.submit").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, uploaded)
        compose.onNodeWithText("A question").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(AttachKind.QUESTION, attach)
        compose.onNodeWithTag("questionnaire.upload.submit").assertIsNotEnabled()
        compose.onNodeWithText("Whole session").performScrollTo().performClick()
        compose.onNodeWithTag("questionnaire.upload.submit").assertIsEnabled()
    }
}
