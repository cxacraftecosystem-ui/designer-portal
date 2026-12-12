import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        freeCompilerArgs.add("-Xjdk-release=17")
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    incremental = false
}

dependencies {
    api(project(":core-imaging"))
    api(project(":core-pipeline"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    compileOnly("com.microsoft.onnxruntime:onnxruntime:1.32.0")
    testImplementation(kotlin("test"))
    testImplementation("com.microsoft.onnxruntime:onnxruntime:1.32.0")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
    environment("TRACE_ENGINE_ROOT", rootProject.projectDir.parentFile.resolve("trace-engine").absolutePath)
}
