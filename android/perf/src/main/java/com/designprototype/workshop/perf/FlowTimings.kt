package com.designprototype.workshop.perf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FlowTimings {
    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val pkg = Report.target
    private val isDr = pkg.startsWith("com.designprototype")
    private val appName = if (isDr) "Design Workshop" else "Field Repository"
    private val out = JSONObject()
    private val errors = JSONArray()
    private val dir: File by lazy {
        File(InstrumentationRegistry.getInstrumentation().context.getExternalFilesDir(null), "perf/ui-${Report.device}-${Report.variant}").apply { mkdirs() }
    }

    private fun shell(command: String): String = runCatching { device.executeShellCommand(command) }.getOrDefault("")

    private fun find(selector: BySelector): UiObject2? = runCatching { device.findObject(selector) }.getOrNull()

    private fun waitMs(selector: BySelector, timeoutMs: Long, from: Long = System.nanoTime()): Double? {
        while (Report.ms(from) < timeoutMs) {
            if (find(selector) != null) return Report.ms(from)
            Thread.sleep(10)
        }
        return null
    }

    private fun waitGoneMs(selector: BySelector, timeoutMs: Long, from: Long): Double? {
        while (Report.ms(from) < timeoutMs) {
            if (find(selector) == null) return Report.ms(from)
            Thread.sleep(10)
        }
        return null
    }

    private fun snap(step: String) {
        runCatching { device.dumpWindowHierarchy(File(dir, "$step.xml")) }
        runCatching { device.takeScreenshot(File(dir, "$step.png")) }
    }

    private fun fail(step: String, why: String) {
        errors.put("$step: $why")
        snap("fail-$step")
    }

    private fun dismissInterruptions() {
        find(By.text("Skip"))?.let { runCatching { it.click() }; Thread.sleep(400) }
        find(By.text("Not now"))?.let { runCatching { it.click() }; Thread.sleep(400) }
        if (find(By.text("Update now")) != null) errors.put("update-required dialog is showing")
    }

    private fun scrollToText(text: String, attempts: Int = 8): UiObject2? {
        var target = find(By.text(text))
        var n = 0
        val w = device.displayWidth
        val h = device.displayHeight
        while (target == null && n < attempts) {
            device.swipe(w / 2, (h * 0.75).toInt(), w / 2, (h * 0.35).toInt(), 25)
            Thread.sleep(300)
            target = find(By.text(text))
            n++
        }
        return target
    }

    private fun nearest(label: String, button: String): UiObject2? {
        val tile = scrollToText(label) ?: return null
        val tb = tile.visibleBounds
        return runCatching { device.findObjects(By.text(button)) }.getOrDefault(emptyList())
            .filter { it.visibleBounds.top >= tb.top - 8 }
            .minByOrNull {
                val b = it.visibleBounds
                val dy = (b.centerY() - tb.centerY()).toLong()
                val dx = (b.centerX() - tb.centerX()).toLong()
                dy * dy * 4 + dx * dx
            }
    }

    private fun home(): Boolean {
        val marker = if (isDr) By.text("What would you like to do?") else By.descStartsWith("Artisans: ")
        repeat(4) {
            dismissInterruptions()
            if (find(marker) != null) return true
            device.pressBack()
            Thread.sleep(700)
        }
        shell("am start -n $pkg/.MainActivity")
        return waitMs(marker, 20_000) != null
    }

    private fun gfx(name: String, swipes: Int = 8): JSONObject {
        shell("dumpsys gfxinfo $pkg reset")
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(swipes) {
            device.swipe(w / 2, (h * 0.80).toInt(), w / 2, (h * 0.25).toInt(), 12)
            Thread.sleep(250)
        }
        repeat(swipes) {
            device.swipe(w / 2, (h * 0.25).toInt(), w / 2, (h * 0.80).toInt(), 12)
            Thread.sleep(250)
        }
        val text = shell("dumpsys gfxinfo $pkg")
        File(dir, "gfxinfo-$name.txt").writeText(text)
        val o = JSONObject()
        val keys = listOf(
            "Total frames rendered", "Janky frames", "Janky frames (legacy)", "50th percentile", "90th percentile",
            "95th percentile", "99th percentile", "Number Missed Vsync", "Number High input latency",
            "Number Slow UI thread", "Number Slow bitmap uploads", "Number Slow issue draw commands",
            "Number Frame deadline missed", "50th gpu percentile", "90th gpu percentile", "99th gpu percentile",
        )
        for (line in text.lineSequence().take(60)) {
            val trimmed = line.trim()
            for (k in keys) if (trimmed.startsWith("$k:") && !o.has(k)) o.put(k, trimmed.substringAfter(":").trim())
        }
        return o
    }

    private fun timed(name: String, reps: Int, prepare: () -> Boolean, act: (Long) -> Double?): JSONObject {
        val values = ArrayList<Double>()
        for (i in 0 until reps) {
            val ok = runCatching { prepare() }.getOrDefault(false)
            if (!ok) { fail("$name-prepare-$i", "could not reach the starting screen"); break }
            val t0 = System.nanoTime()
            val v = runCatching { act(t0) }.getOrNull()
            if (v == null) { fail("$name-$i", "the end marker never appeared"); break }
            values += v
        }
        return Report.stats(values)
    }

    private fun openRecordsList(): Boolean {
        if (!home()) return false
        if (isDr) {
            val group = scrollToText("Records") ?: return false
            if (find(By.text("Artisan")) == null) { group.click(); Thread.sleep(500) }
        }
        return nearest("Artisan", "Update") != null
    }

    private val listHeader get() = if (isDr) By.text("Existing artisan records") else By.text("Update existing artisan")

    @Test
    fun flows() {
        Configurator.getInstance().setWaitForIdleTimeout(0)
        Configurator.getInstance().setWaitForSelectorTimeout(0)
        Configurator.getInstance().setActionAcknowledgmentTimeout(0)

        val contentMarker = By.descStartsWith("Artisans: ")
        out.put("coldToHomeMs", timed("cold-to-home", 3, {
            shell("am force-stop $pkg"); Thread.sleep(1500); true
        }) { t0 ->
            shell("am start -n $pkg/.MainActivity")
            val first = waitMs(if (isDr) By.text("What would you like to do?") else By.text("Artisan"), 30_000, t0)
            dismissInterruptions()
            first
        })
        out.put("coldToStatsMs", timed("cold-to-stats", 3, {
            shell("am force-stop $pkg"); Thread.sleep(1500); true
        }) { t0 ->
            shell("am start -n $pkg/.MainActivity")
            waitMs(contentMarker, 30_000, t0)
        })
        snap("home")

        out.put("recordsListOpenMs", timed("records-list", 3, { openRecordsList() }) { t0 ->
            nearest("Artisan", "Update")!!.click()
            waitMs(listHeader, 20_000, t0)
        })
        out.put("recordsListFirstRowMs", timed("records-first-row", 3, { openRecordsList() }) { t0 ->
            nearest("Artisan", "Update")!!.click()
            waitMs(By.text("Meera Devi"), 20_000, t0)
        })
        if (openRecordsList()) {
            nearest("Artisan", "Update")?.click()
            waitMs(By.text("Meera Devi"), 20_000)
            Thread.sleep(1500)
            snap("records-list")
            out.put("recordsListRowsVisible", runCatching { device.findObjects(By.textStartsWith("Meera Devi")).size }.getOrDefault(-1))
            out.put("recordsListFrames", gfx("records-list"))
        } else fail("records-scroll", "list did not open")

        out.put("openRecordMs", timed("open-record", 3, {
            if (find(By.text("Meera Devi")) == null) { openRecordsList(); nearest("Artisan", "Update")?.click(); waitMs(By.text("Meera Devi"), 20_000) }
            find(By.text("Meera Devi")) != null
        }) { t0 ->
            find(By.text("Meera Devi"))!!.click()
            val craft = waitMs(By.text("Craft"), 20_000, t0)
            if (craft != null) waitGoneMs(By.textStartsWith("Loading"), 20_000, t0)?.let { maxOf(it, craft) } ?: craft else null
        }.also { snap("record-detail"); device.pressBack(); Thread.sleep(600) })

        out.put("searchMs", timed("search", 3, {
            home()
            val bar = find(By.desc("$appName. Search"))
            bar?.click()
            Thread.sleep(600)
            find(By.desc("Search $appName")) != null || find(By.text("Search $appName")) != null
        }) { t0 ->
            val input = find(By.desc("Search $appName")) ?: find(By.text("Search $appName"))
            input!!.text = "Meera"
            val t1 = System.nanoTime()
            val got = waitMs(By.textStartsWith("See all records for"), 20_000, t1)
            if (got != null) out.put("searchFromLastKeyMs", got)
            got?.let { Report.ms(t0) }
        }.also { snap("search"); device.pressBack(); Thread.sleep(400); device.pressBack(); Thread.sleep(400) })

        out.put("explorerOpenMs", timed("explorer", 2, {
            home()
            val browse = find(By.desc("Browse"))
            browse?.click()
            Thread.sleep(600)
            find(By.text("Data")) != null
        }) { t0 ->
            find(By.text("Data"))!!.click()
            val title = waitMs(By.text("View data"), 20_000, t0)
            Thread.sleep(50)
            title
        }.also { Thread.sleep(2500); snap("explorer") })
        runCatching { out.put("explorerFrames", gfx("explorer")) }

        out.put("sessionsOpenMs", timed("sessions", 2, {
            home()
            if (isDr) {
                val group = scrollToText("Records")
                if (find(By.text("Questionnaire")) == null) group?.click()
                Thread.sleep(500)
            }
            nearest("Questionnaire", "New interview") != null
        }) { t0 ->
            nearest("Questionnaire", "New interview")!!.click()
            waitMs(By.text("Sessions"), 20_000, t0)
        }.also { Thread.sleep(2500); snap("sessions") })
        runCatching { out.put("sessionsFrames", gfx("sessions", 4)) }

        runCatching {
            home()
            val media = find(By.descStartsWith("Media files: "))
            out.put("mediaStat", media?.contentDescription ?: "absent")
        }
        out.put("errors", errors)
        Report.write("flows", out)
    }
}
