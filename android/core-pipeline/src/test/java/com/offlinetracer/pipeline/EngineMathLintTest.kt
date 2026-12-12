package com.offlinetracer.pipeline

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

class EngineMathLintTest {

    private val transcendental = "exp|ln|ln1p|log|log10|log2|log1p|expm1|pow|sin|cos|tan|asin|acos|atan|atan2|sinh|cosh|tanh|asinh|acosh|atanh|cbrt|hypot"

    private val rules = listOf(
        Regex("""import\s+kotlin\.math\.($transcendental)\b""") to
            "kotlin.math transcendental functions call java.lang.Math, whose last bit differs from V8; use StrictMath or DetMath",
        Regex("""import\s+kotlin\.math\.\*""") to "import kotlin.math functions by name so the transcendental ones stay visible",
        Regex("""(?<![A-Za-z0-9_])Math\.($transcendental)\s*\(""") to
            "java.lang.Math transcendental functions are JIT intrinsics whose last bit differs from V8; use StrictMath or DetMath",
        Regex("""StrictMath\.(pow|cbrt|hypot)\s*\(""") to "V8's pow, cbrt and hypot are not fdlibm; use DetMath, which both engines compute alike",
        Regex("""(?<!DetMath)(?<!StrictMath)\.pow\s*\(""") to "Float.pow and Double.pow call java.lang.Math.pow; use DetMath.pow",
    )

    @Test
    fun engineModulesUseOnlyFunctionsBothEnginesComputeAlike() {
        val android = androidDir()
        val modules = listOf("core-imaging", "core-vector", "core-pipeline", "core-export", "core-models")
        val problems = ArrayList<String>()
        var scanned = 0
        for (module in modules) {
            val main = File(android, "$module/src/main")
            if (!main.isDirectory) continue
            main.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
                scanned++
                file.readLines().forEachIndexed { index, line ->
                    for ((rule, why) in rules) {
                        if (rule.containsMatchIn(line)) problems.add("${file.relativeTo(android)}:${index + 1}: $why")
                    }
                }
            }
        }
        assertTrue(scanned > 0, "no engine sources were found under $android")
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private fun androidDir(): File {
        var here: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        var levels = 0
        while (here != null && levels <= 6) {
            if (File(here, "core-imaging/src/main").isDirectory) return here
            val nested = File(here, "android")
            if (File(nested, "core-imaging/src/main").isDirectory) return nested
            here = here.parentFile
            levels++
        }
        fail("the android modules were not found above ${System.getProperty("user.dir")}")
    }
}
