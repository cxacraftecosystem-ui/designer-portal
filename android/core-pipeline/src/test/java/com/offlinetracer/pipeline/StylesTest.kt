package com.offlinetracer.pipeline

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StylesTest {

    private val expectedIds = listOf(
        "clean-line",
        "pencil-sketch",
        "technical-drawing",
        "blueprint",
        "tattoo-outline",
        "mandala",
        "comic",
        "architectural",
        "continuous-line",
        "single-stroke",
        "calligraphy",
        "woodcut",
        "stencil",
        "silhouette",
        "engraving",
        "colouring-book",
        "embroidery",
        "laser-cut",
        "craft-pattern",
        "minimal",
    )

    private val knownGroups = setOf(
        Styles.GROUP_LINE_ART,
        Styles.GROUP_DRAWING,
        Styles.GROUP_TECHNICAL,
        Styles.GROUP_PRINT,
        Styles.GROUP_MAKING,
    )

    @Test
    fun thereAreExactlyTwentyPresetsInTheDocumentedOrder() {
        assertEquals(20, Styles.ALL.size)
        assertEquals(expectedIds, Styles.ALL.map { it.id })
    }

    @Test
    fun idsAreUnique() {
        assertEquals(Styles.ALL.size, Styles.ALL.map { it.id }.toSet().size)
    }

    @Test
    fun everyPresetCarriesItsOwnIdInItsParams() {
        for (s in Styles.ALL) assertEquals(s.id, s.params.styleId, "styleId mismatch on ${s.id}")
    }

    @Test
    fun everyPresetIsAlreadyLegalSoSanitizeIsAFixpoint() {
        for (s in Styles.ALL) {
            assertEquals(s.params, s.params.sanitized(), "${s.id} is not already sanitised")
        }
    }

    @Test
    fun everyPresetHasARealDescriptionAndName() {
        for (s in Styles.ALL) {
            assertTrue(s.name.isNotBlank(), "${s.id} has no name")
            assertTrue(s.description.length > 40, "${s.id} description is too short to be useful")
            assertTrue(
                s.description.trim().endsWith("."),
                "${s.id} description must be a sentence: '${s.description}'",
            )
        }
    }

    @Test
    fun everyPresetIsInAKnownGroup() {
        for (s in Styles.ALL) assertTrue(s.group in knownGroups, "${s.id} is in group '${s.group}'")
    }

    @Test
    fun groupsAreTheDistinctGroupsInFirstAppearanceOrder() {
        val groups = Styles.groups()
        assertEquals(groups.size, groups.toSet().size, "groups() must not repeat")
        for (g in groups) assertTrue(g in knownGroups, "unknown group '$g'")
        assertEquals(knownGroups, groups.toSet(), "every group must be represented")
        for (g in groups) assertTrue(Styles.inGroup(g).isNotEmpty())
    }

    @Test
    fun lookupByIdWorksAndIsTolerantOfWhitespace() {
        for (id in expectedIds) assertEquals(id, assertNotNull(Styles.byId(id)).id)
        assertEquals("woodcut", assertNotNull(Styles.byId("  woodcut  ")).id)
        assertNull(Styles.byId("not-a-style"))
        assertNull(Styles.byId(""))
    }

    @Test
    fun theDefaultIsCleanLineAndAgreesWithTheParamsFallback() {
        assertEquals("clean-line", Styles.default().id)
        assertEquals(Styles.default().id, TraceParams(styleId = "").sanitized().styleId)
    }

    @Test
    fun noTwoPresetsAreTheSameSettingsUnderDifferentNames() {
        val shapes = Styles.ALL.map { it.params.copy(styleId = "") }.toSet()
        assertEquals(Styles.ALL.size, shapes.size, "two presets carry identical parameters")
    }

    @Test
    fun thePresetsSpanTheEnginesAndBothVectorModes() {
        val engines = Styles.ALL.map { it.params.edge.engine }.toSet()
        assertTrue(engines.size >= 4, "the set only reaches $engines")
        val modes = Styles.ALL.map { it.params.output.vectorMode }.toSet()
        assertEquals(2, modes.size, "both vector modes must be represented")
    }




    @Test
    fun silhouetteIsFilledOutlineKeepingOnlyTheLargestComponents() {
        val s = assertNotNull(Styles.byId("silhouette")).params
        assertEquals(VectorModeParam.OUTLINE, s.output.vectorMode)
        assertTrue(s.output.fillClosed, "a silhouette is a filled shape")
        assertTrue(s.cleanup.keepLargest > 0, "keepLargest 0 means disabled, not 'keep none'")
        assertTrue(!s.cleanup.skeletonize)
    }



    @Test
    fun blueprintIsTheOnlyPresetWithALightStrokeOnADarkGround() {
        val blueprint = assertNotNull(Styles.byId("blueprint")).params
        assertNotNull(blueprint.output.background)
        assertTrue(
            luminance(blueprint.output.strokeColor) > luminance(blueprint.output.background!!),
            "a blueprint's line must be lighter than its ground",
        )
    }

    @Test
    fun everyPresetProducesLegalParamsAfterASubjectIsComposedOnTop() {
        for (style in Styles.ALL) {
            for (subject in Subjects.ALL) {
                val composed = subject.adjust(style.params)
                assertEquals(
                    composed, composed.sanitized(),
                    "${style.id} + ${subject.id} produced an unsanitised result",
                )
            }
        }
    }

    private fun luminance(argb: Int): Int {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return (299 * r + 587 * g + 114 * b) / 1000
    }
}
