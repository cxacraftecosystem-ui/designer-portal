package com.designprototype.workshop

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.designprototype.workshop.data.DW_IMAGE_MODEL_NAFNET
import com.designprototype.workshop.data.DW_IMAGE_MODEL_TEED
import com.designprototype.workshop.data.DW_MODEL_ARTIFACT_KIND_IMAGE
import com.designprototype.workshop.data.DwAsrManifestFile
import com.designprototype.workshop.data.DwDeviceMeasurement
import com.designprototype.workshop.data.DwImageModel
import com.designprototype.workshop.data.DwModelArtifactListing
import com.designprototype.workshop.data.DwModelArtifactRow
import com.designprototype.workshop.data.dwLearnedDenoiseStep
import com.designprototype.workshop.data.dwLearnedOfferedIds
import com.designprototype.workshop.data.dwLearnedStep
import com.designprototype.workshop.data.dwModelArtifactFilePath
import com.designprototype.workshop.ui.DesignWorkshopTheme
import com.designprototype.workshop.ui.designworkshop.DW_TRACE_EDGE_ENGINE_CONTROL
import com.designprototype.workshop.ui.designworkshop.DwLearnedDenoiseRow
import com.designprototype.workshop.ui.designworkshop.DwLearnedTileProgress
import com.designprototype.workshop.ui.designworkshop.DwPanelLabel
import com.designprototype.workshop.ui.designworkshop.DwTraceChoiceRow
import com.designprototype.workshop.ui.designworkshop.DwTraceLearned
import com.designprototype.workshop.ui.field
import com.offlinetracer.models.DenoiseProbe
import com.offlinetracer.models.LearnedCleanPhoto
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LearnedModelsShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private val mib = 1024L * 1024L

    private val device = DwDeviceMeasurement(
        totalRamBytes = 8_000L * mib,
        lowRamDevice = false,
        freeStorageBytes = 16L * 1024L * mib,
        abis = listOf("arm64-v8a"),
    )

    private fun row(model: DwImageModel) = DwModelArtifactRow(
        artifactId = model.artifactId,
        kind = DW_MODEL_ARTIFACT_KIND_IMAGE,
        role = model.role.wire,
        available = true,
        totalBytes = model.file.bytes,
        files = listOf(
            DwAsrManifestFile(
                fileName = model.file.fileName,
                url = "/api/${dwModelArtifactFilePath(model.artifactId, model.file.fileName)}",
                bytes = model.file.bytes,
                sha256 = model.file.sha256,
                available = true,
            ),
        ),
    )

    private val offered = dwLearnedOfferedIds(
        DwModelArtifactListing(listOf(row(DW_IMAGE_MODEL_TEED), row(DW_IMAGE_MODEL_NAFNET))),
        emptySet(),
        device,
    )

    private val probe = DenoiseProbe(12, 780.0, 9_360.0, LearnedCleanPhoto.BUDGET_MS)

    private fun edges(installed: Boolean, downloading: Boolean, received: Long = 0L): DwTraceLearned {
        val model = DW_IMAGE_MODEL_TEED
        val step = dwLearnedStep(model.artifactId in offered, installed, downloading)!!
        return DwTraceLearned(step, model.file.bytes, received)
    }

    private fun denoise(installed: Boolean, downloading: Boolean, received: Long = 0L): DwTraceLearned {
        val model = DW_IMAGE_MODEL_NAFNET
        val step = dwLearnedDenoiseStep(model.artifactId in offered, installed, downloading, probe, beneficial = true)!!
        return DwTraceLearned(step, model.file.bytes, received)
    }

    @Composable
    private fun Card(content: @Composable ColumnScope.() -> Unit) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.field.surface100, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            content = content,
        )
    }

    private fun shoot(name: String, widthDp: Int, heightDp: Int, density: Float, body: @Composable ColumnScope.() -> Unit) {
        compose.setContent {
            DesignWorkshopTheme(darkTheme = false) {
                CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                    Box(
                        Modifier
                            .requiredSize(widthDp.dp, heightDp.dp)
                            .background(MaterialTheme.colorScheme.background)
                            .testTag("design.frame"),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Column(
                            modifier = Modifier.widthIn(max = 640.dp).fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            content = body,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        Thread.sleep(400)
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap()
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "design-fidelity/AndroidLearnedModels")
        root.mkdirs()
        File(root, "impl-android-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun edgeStates(name: String, widthDp: Int, heightDp: Int, density: Float, states: List<Pair<String, DwTraceLearned>>) {
        assertEquals(setOf(DW_IMAGE_MODEL_TEED.artifactId, DW_IMAGE_MODEL_NAFNET.artifactId), offered)
        val control = DW_TRACE_EDGE_ENGINE_CONTROL!!
        shoot(name, widthDp, heightDp, density) {
            states.forEach { (selected, learned) ->
                Card {
                    DwPanelLabel(control.group)
                    DwTraceChoiceRow(control, selected, selected == "MODEL", true, null, {}, learned)
                }
            }
        }
    }

    private val download get() = "FDOG" to edges(installed = false, downloading = false)

    private val downloading get() = "FDOG" to edges(installed = false, downloading = true, received = 131_072L)

    private val ready get() = "MODEL" to edges(installed = true, downloading = false)

    private fun denoiseStates(name: String, widthDp: Int, heightDp: Int, density: Float) {
        shoot(name, widthDp, heightDp, density) {
            Card { DwLearnedDenoiseRow(denoise(installed = false, downloading = false), null, false, true) {} }
            Card { DwLearnedDenoiseRow(denoise(installed = false, downloading = true, received = 21_400_000L), null, false, true) {} }
            Card { DwLearnedDenoiseRow(denoise(installed = true, downloading = false), probe, true, true) {} }
            Card { DwLearnedTileProgress(5, 12) }
        }
    }

    @Test fun edgesPhone() = edgeStates("edges-phone", 390, 844, 2f, listOf(download))

    @Test fun edgesDownloadingPhone() = edgeStates("edges-downloading-phone", 390, 844, 2f, listOf(downloading))

    @Test fun edgesReadyPhone() = edgeStates("edges-ready-phone", 390, 844, 2f, listOf(ready))

    @Test fun edgesTablet() = edgeStates("edges-tablet", 1280, 1000, 1f, listOf(download, downloading, ready))

    @Test fun denoisePhone() = denoiseStates("denoise-phone", 390, 844, 2f)

    @Test fun denoiseTablet() = denoiseStates("denoise-tablet", 1280, 800, 1f)
}
