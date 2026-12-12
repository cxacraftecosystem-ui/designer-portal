package com.designprototype.workshop.explorer.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.designprototype.workshop.data.ExportScale
import com.designprototype.workshop.ui.DesignWorkshopTheme
import com.designprototype.workshop.ui.Text
import com.designprototype.workshop.ui.designworkshop.DwTraceExportSize
import com.designprototype.workshop.ui.field
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TraceScaleShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun shoot(variant: String, scaled: Boolean, widthDp: Int, heightDp: Int, density: Float, dark: Boolean = false) {
        val mmPerPx = if (scaled) ExportScale.scaleFromReference(1000.0, 210.0)?.mmPerPx else null
        val label = ExportScale.exportSizeLabel(1000.0, 705.0, mmPerPx)
        compose.setContent {
            DesignWorkshopTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        Box(
                            Modifier.requiredSize(widthDp.dp, heightDp.dp)
                                .background(MaterialTheme.colorScheme.background)
                                .testTag("design.frame")
                                .padding(16.dp),
                        ) {
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(16.dp))
                                    .border(1.dp, MaterialTheme.field.hairline, RoundedCornerShape(16.dp))
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "Save this drawing",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    "5 formats. The drawing is the same in all of them; what changes is which machine can open it.",
                                    color = MaterialTheme.field.muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 16.sp,
                                )
                                DwTraceExportSize(label = label, scaled = scaled)
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(if (scaled) "210 × 148 mm" else ExportScale.NOT_TO_SCALE).assertExists()
        val bitmap = compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap()
        val root = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "design-fidelity/AndroidTraceScale")
        root.mkdirs()
        File(root, "impl-android-$variant.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun scaledPhone() = shoot("scaled-phone", true, 390, 420, 2f)

    @Test fun unscaledPhone() = shoot("unscaled-phone", false, 390, 420, 2f)

    @Test fun scaledTablet() = shoot("scaled-tablet", true, 1280, 400, 1f)

    @Test fun unscaledTablet() = shoot("unscaled-tablet", false, 1280, 400, 1f)

    @Test fun scaledPhoneDark() = shoot("scaled-phone-dark", true, 390, 420, 2f, dark = true)
}
