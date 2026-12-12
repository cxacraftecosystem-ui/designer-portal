package com.designprototype.workshop.data

import com.designprototype.workshop.explorer.data.ExplorerPaths
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaCdnHostTest {

    private val signed =
        "https://d111111abcdef8.cloudfront.net/media/u1/pit-loom.jpg" +
            "?response-content-type=image%2Fjpeg" +
            "&Expires=1788429600" +
            "&Signature=Q2xvdWRGcm9udA__~abc-def" +
            "&Key-Pair-Id=K2JCJMDEHXQW5F"

    @Test
    fun `a CloudFront redirect target is used as it is`() {
        assertTrue(ExplorerPaths.absolute(signed))
        assertEquals(signed, ExplorerPaths.resolve("https://d3ekigkotd1xa2.cloudfront.net/api/", signed))
    }

    @Test
    fun `the network security config pins no media host`() {
        val config = listOf(
            File("src/main/res/xml/network_security_config.xml"),
            File("app/src/main/res/xml/network_security_config.xml"),
        ).first { it.exists() }.readText()
        assertFalse(config.contains("<pin-set"))
        assertFalse(config.contains("amazonaws.com"))
    }
}
