package com.designprototype.workshop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.designprototype.workshop.data.UserDto
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StaticControlsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private companion object {
        const val EDGE_RASTER_NOISE = 2
    }

    private class Shot(val width: Int, val pixels: IntArray)

    private fun shot(tag: String): Shot {
        val image = compose.onNodeWithTag(tag).captureToImage()
        return Shot(image.width, IntArray(image.width * image.height).also { image.readPixels(it) })
    }

    private fun channelDelta(a: Int, b: Int): Int =
        (0 until 32 step 8).maxOf { shift -> abs((a ushr shift and 0xFF) - (b ushr shift and 0xFF)) }

    private fun difference(before: Shot, after: Shot, tolerance: Int = 0): String {
        if (before.width != after.width || before.pixels.size != after.pixels.size) {
            return "the captures differ in size: ${before.width}x${before.pixels.size / before.width} and ${after.width}x${after.pixels.size / after.width}"
        }
        val deltas = IntArray(before.pixels.size) { channelDelta(before.pixels[it], after.pixels[it]) }
        val changed = deltas.indices.filter { deltas[it] > tolerance }
        if (changed.isEmpty()) return ""
        val xs = changed.map { it % before.width }
        val ys = changed.map { it / before.width }
        val samples = changed.sortedByDescending { deltas[it] }.take(8).joinToString { "(${it % before.width},${it / before.width}) %08X to %08X".format(before.pixels[it], after.pixels[it]) }
        return "${changed.size} of ${before.pixels.size} pixels differ by more than $tolerance (largest channel difference ${deltas.max()}, ${deltas.count { it > 0 }} differ at all) in x ${xs.min()}..${xs.max()}, y ${ys.min()}..${ys.max()} of a ${before.width}x${before.pixels.size / before.width} frame: $samples"
    }

    @Test
    fun theCheckboxHasNoAnimatedIntermediateState() {
        var checked by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.background(Color.White).padding(8.dp).testTag("frame")) {
                    FieldCheckbox(checked = checked, onCheckedChange = { checked = it }, modifier = Modifier.testTag("check"))
                }
            }
        }
        compose.waitForIdle()
        val unchecked = shot("frame")
        compose.mainClock.autoAdvance = false

        compose.onNodeWithTag("check").performClick()
        compose.mainClock.advanceTimeByFrame()
        val firstFrame = shot("frame")
        compose.mainClock.advanceTimeBy(16L)
        val secondFrame = shot("frame")
        compose.mainClock.advanceTimeBy(1_000L)
        val settled = shot("frame")
        assertTrue(checked)
        assertNotEquals("the first frame after the tap must already show the tick", "", difference(unchecked, firstFrame, EDGE_RASTER_NOISE))
        assertEquals("no frame between the tap and the settled tick may differ", "", difference(firstFrame, secondFrame))
        assertEquals("no frame between the tap and the settled tick may differ", "", difference(firstFrame, settled))

        compose.onNodeWithTag("check").performClick()
        compose.mainClock.advanceTimeByFrame()
        val clearedFirst = shot("frame")
        compose.mainClock.advanceTimeBy(1_000L)
        val clearedSettled = shot("frame")
        assertFalse(checked)
        assertEquals("no frame after the untick may differ", "", difference(clearedFirst, clearedSettled))
        assertEquals("the cleared box must look as it did before the tick", "", difference(unchecked, clearedFirst, EDGE_RASTER_NOISE))
    }

    @Test
    fun theTickIsAStraightTwoSegmentPath() {
        assertEquals(3, FieldCheckboxDefaults.tickPoints.size)
        val (start, corner, end) = FieldCheckboxDefaults.tickPoints
        assertTrue(corner.y > start.y && corner.y > end.y)
        assertTrue(start.x < corner.x && corner.x < end.x)
    }

    @Test
    fun everyMultiSelectOffersSelectAllAndClearAll() {
        compose.setContent {
            MaterialTheme {
                SearchableMultiSelectField(
                    label = "Record types",
                    options = listOf("Artisans", "Workshops", "Products", "Tools", "Media").map { SelectOption(it.lowercase(), it) },
                    selected = emptySet(),
                    onSelectedChange = {},
                )
            }
        }
        compose.onNode(hasContentDescription("Record types", substring = true)).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Select all 5 shown").assertIsDisplayed()
        compose.onNodeWithText("Clear all").assertIsDisplayed()
    }

    @Test
    fun theDataEntryIsReachableAtFontScaleTwo() {
        val user = UserDto(id = "u1", email = "admin@example.org", name = "Release gate admin", role = "ADMIN", canDownloadDataset = true)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                MaterialTheme {
                    AppNavigationDrawerContent(user = user, adminMode = false, onNavigate = {}, onToggleAdminView = {}, onLogout = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("nav.view_data").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Data").assertIsDisplayed()
        compose.onNode(hasContentDescription("Logout")).performScrollTo().assertIsDisplayed()
    }
}
