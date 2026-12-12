package com.designprototype.workshop.perf

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupMacro {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private fun measure(mode: CompilationMode, startup: StartupMode) = rule.measureRepeated(
        packageName = Report.target,
        metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
        compilationMode = mode,
        startupMode = startup,
        iterations = Report.arg("perfMacroIterations", "5").toInt(),
        setupBlock = { pressHome() },
    ) {
        startActivityAndWait()
        device.waitForIdle(2000)
    }

    @Test
    fun coldNoProfile() = measure(CompilationMode.None(), StartupMode.COLD)

    @Test
    fun coldProfileGuided() = measure(CompilationMode.Partial(BaselineProfileMode.Disable, warmupIterations = 3), StartupMode.COLD)

    @Test
    fun coldFullAot() = measure(CompilationMode.Full(), StartupMode.COLD)

    @Test
    fun warmNoProfile() = measure(CompilationMode.None(), StartupMode.WARM)

    @Test
    fun hotNoProfile() = measure(CompilationMode.None(), StartupMode.HOT)
}
