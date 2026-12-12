package com.designprototype.workshop.ui.designworkshop

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.designprototype.workshop.AndroidSavedMediaPreview
import com.designprototype.workshop.data.CleanPhotoCopy
import com.designprototype.workshop.data.CleanPhotoEngines
import com.designprototype.workshop.data.CleanPhotoOutcome
import com.designprototype.workshop.data.MediaFileDto
import com.designprototype.workshop.explorer.portal.DesignTheme
import com.designprototype.workshop.ui.MediaViewerContent
import com.designprototype.workshop.ui.Text
import com.offlinetracer.imaging.RgbaImage
import com.offlinetracer.pipeline.CancellationToken
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import kotlin.math.hypot
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class CleanPhotoShotsTest {
    @get:Rule
    val compose = createComposeRule()

    private val board = "clean-AndroidCleanPhoto"

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun save(name: String, bitmap: Bitmap) {
        val root = File(context.getExternalFilesDir(null), "design-fidelity/$board")
        root.mkdirs()
        File(root, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(variant: String, tablet: Boolean = false, content: @Composable () -> Unit) {
        val widthDp = if (tablet) 1280 else 390
        val heightDp = if (tablet) 800 else 844
        compose.setContent {
            DesignTheme(false) {
                CompositionLocalProvider(LocalDensity provides Density(if (tablet) 1f else 2f, 1f)) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
                        Box(Modifier.requiredSize(widthDp.dp, heightDp.dp).background(MaterialTheme.colorScheme.background).testTag("design.frame"), contentAlignment = Alignment.TopCenter) {
                            content()
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        val suffix = listOfNotNull(variant, if (tablet) "tablet" else null).joinToString("-")
        save("impl-android-$suffix", compose.onNodeWithTag("design.frame").captureToImage().asAndroidBitmap())
    }

    private fun bitmapOf(image: RgbaImage): Bitmap =
        Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)

    private fun jpeg(name: String, image: RgbaImage): Uri {
        val dir = File(context.cacheDir, "clean-shots").apply { mkdirs() }
        val file = File(dir, name)
        file.outputStream().use { bitmapOf(image).compress(Bitmap.CompressFormat.JPEG, CleanPhotoEngines.current.jpegQuality, it) }
        return Uri.fromFile(file)
    }

    private val originalUri: Uri by lazy { jpeg("original.jpg", photo) }

    private val cleanedUri: Uri by lazy { jpeg("cleaned.jpg", cleaned.image) }

    private val originalName = "DesignWorkshop_Product_2026-12-11_1042_Bagru-Jaipur_Hand-Block-Printing_Indigo-Dabu-Saree_Photo_03.jpg"
    private val cleanedName = "DesignWorkshop_Product_2026-12-11_1100_Cleaned-Photo.jpg"
    private val otherName = "DesignWorkshop_Product_2026-12-11_1044_Bagru-Jaipur_Hand-Block-Printing_Indigo-Dabu-Saree_Photo_04.jpg"

    @Composable
    private fun viewer() {
        MediaViewerContent(uri = originalUri, mediaType = "IMAGE", onSave = {}, onDismiss = {}, onClean = {})
    }

    @Composable
    private fun wipe(lit: Boolean = false) {
        val outcome = if (lit) evened else cleaned
        val ready = DwCleanState.Ready(
            DwCleanPlates(
                before = bitmapOf(photo).asImageBitmap(),
                after = bitmapOf(outcome.image).asImageBitmap(),
                width = outcome.image.width,
                height = outcome.image.height,
                derivation = outcome.derivation,
            )
        )
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) {
            DwCleanPhotoPanel(
                state = ready,
                saving = false,
                saveError = null,
                showEvenOut = CleanPhotoEngines.current.supportsFlatten,
                evenOut = lit,
                onEvenOut = {},
                onCancel = {},
                onSave = {},
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp),
            )
        }
    }

    @Composable
    private fun list() {
        val local = LocalContext.current
        val original = originalUri.toString()
        val copy = cleanedUri.toString()
        val rows = listOf(
            MediaFileDto(
                id = "c1", originalFilename = cleanedName, mediaType = "IMAGE", mimeType = "image/jpeg", url = copy,
                linkedRecordType = "product", linkedRecordId = "p1", derivedFromId = "o1", derivation = cleaned.derivation,
            ),
            MediaFileDto(
                id = "o1", originalFilename = originalName, mediaType = "IMAGE", mimeType = "image/jpeg", url = original,
                linkedRecordType = "product", linkedRecordId = "p1", derivedCopyIds = listOf("c1"),
            ),
            MediaFileDto(
                id = "x1", originalFilename = otherName, mediaType = "IMAGE", mimeType = "image/jpeg", url = original,
                linkedRecordType = "product", linkedRecordId = "p1",
            ),
        )
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Recent saved media", display = true, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            CleanPhotoCopy.besideOriginals(rows).forEach { AndroidSavedMediaPreview(context = local, media = it) }
        }
    }

    @Test fun viewerPhone() = shoot("viewer") { viewer() }
    @Test fun viewerTablet() = shoot("viewer", tablet = true) { viewer() }
    @Test fun wipePhone() = shoot("wipe") { wipe() }
    @Test fun wipeTablet() = shoot("wipe", tablet = true) { wipe() }
    @Test fun lightingPhone() = shoot("lighting") { wipe(lit = true) }
    @Test fun lightingTablet() = shoot("lighting", tablet = true) { wipe(lit = true) }
    @Test fun listPhone() = shoot("list") { list() }
    @Test fun listTablet() = shoot("list", tablet = true) { list() }

    private companion object {
        val photo: RgbaImage by lazy { sample(720, 540) }
        val cleaned: CleanPhotoOutcome by lazy { CleanPhotoEngines.current.clean(photo, false, CancellationToken()) }
        val evened: CleanPhotoOutcome by lazy { CleanPhotoEngines.current.clean(photo, true, CancellationToken()) }

        fun sample(width: Int, height: Int): RgbaImage {
            val random = Random(11)
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val ring = hypot(x - width / 2.0, y - height / 2.0) % 72.0 < 20.0
                    val block = ((x / 48) + (y / 48)) % 2 == 0
                    val (r, g, b) = when {
                        ring -> Triple(36, 54, 122)
                        block -> Triple(214, 184, 140)
                        else -> Triple(176, 86, 54)
                    }
                    val grain = random.nextGaussian() * 18.0
                    fun channel(v: Int) = (v + grain).roundToInt().coerceIn(0, 255)
                    pixels[y * width + x] = (0xFF shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
                }
            }
            return RgbaImage(width, height, pixels)
        }
    }
}
