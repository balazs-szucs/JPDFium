import jpdfium.HostPlatform
import org.gradle.api.file.RelativePath

plugins {
    id("jpdfium.library-conventions")
}

// The module has no descriptor because it is compiled against vips-ffm's
// automatic modules, so give the jar a stable module name for the module path.
tasks.named<Jar>("jar") {
    manifest {
        attributes["Automatic-Module-Name"] = "stirling.software.jpdfium.vips"
    }
}

publishing {
    publications {
        getByName<MavenPublication>("mavenJava") {
            pom {
                name.set("JPDFium libvips support")
                description.set("Optional libvips image encoding for JPDFium: WebP, HEIC, AVIF, JXL, and JPEG 2000")
            }
        }
    }
}

// The vips natives platform for tests: -Pjpdfium.testVipsNatives=vips-<platform>,
// defaulting to the same host platform as -Pjpdfium.testNatives.
val hostPlatform = HostPlatform.detect()
val testNatives = (findProperty("jpdfium.testNatives") ?: hostPlatform).toString()
val testVipsNatives = (findProperty("jpdfium.testVipsNatives") ?: "vips-$testNatives").toString()

// The vips tests read a sample PDF from the classpath. jpdfium leaves its
// GraalVM smoke fixtures out of the published jar, so this module carries its own
// copy under src/test/resources instead of depending on jpdfium's artifact.
dependencies {
    api(project(":jpdfium"))
    implementation(libs.vips.ffm)
    implementation(libs.xz)
    testImplementation(libs.pdfbox)
    // Bring the bundled vips natives onto the TEST runtime classpath only, so
    // VipsNatives finds /natives/vips-<platform>/ and the vipsSmokeTest (and
    // the other vips tests) exercise the exact bundled libvips being shipped.
    // Resolved lazily by Gradle; a no-op when the dist dir is empty (tests then
    // fall back to a system libvips or skip).
    findProject(":jpdfium-natives:jpdfium-natives-$testNatives")?.let {
        testRuntimeOnly(it)
    }
    findProject(":jpdfium-natives:jpdfium-natives-$testVipsNatives")?.let {
        testRuntimeOnly(it)
    }
}

// Jazzer fuzz source set. It lives outside src/test so the target is visible
// to fuzzing tooling and to Scorecard's Fuzzing check.
val fuzzSourceSet = sourceSets.create("fuzz") {
    java.srcDir("src/fuzz/java")
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += output + compileClasspath
}
configurations["fuzzImplementation"].extendsFrom(configurations.implementation.get())
configurations["fuzzRuntimeOnly"].extendsFrom(configurations.runtimeOnly.get())
configurations["fuzzRuntimeClasspath"].extendsFrom(configurations.runtimeClasspath.get())

dependencies {
    "fuzzRuntimeOnly"("com.code-intelligence:jazzer:0.30.0")
    findProject(":jpdfium-natives:jpdfium-natives-$testNatives")?.let {
        "fuzzRuntimeOnly"(it)
    }
    findProject(":jpdfium-natives:jpdfium-natives-$testVipsNatives")?.let {
        "fuzzRuntimeOnly"(it)
    }
}

val vipsSeedDir = layout.buildDirectory.dir("fuzz/seeds/images")
val vipsEncodeSeedDir = layout.buildDirectory.dir("fuzz/seeds/encode")
val vipsBundleSeedDir = layout.buildDirectory.dir("fuzz/seeds/bundle")
val vipsCorpusDir = layout.buildDirectory.dir("fuzz/corpus/images")
val vipsEncodeCorpusDir = layout.buildDirectory.dir("fuzz/corpus/encode")
val vipsBundleCorpusDir = layout.buildDirectory.dir("fuzz/corpus/bundle")
val vipsDict = rootProject.file("native/bridge/fuzz/image_vips.dict")
val vipsImageExtensions = listOf(
    "png", "jpg", "jpeg", "gif", "bmp", "tif", "tiff", "webp",
    "jp2", "jxl", "heic", "heif", "avif"
)
val vipsCorpus = tasks.register<Sync>("vipsCorpus") {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(rootProject.file("jpdfium-fuzz/src/main/resources/fuzz/images")) {
        eachFile { relativePath = RelativePath(true, name) }
    }
    from(rootProject.file("jpdfium/src/test/resources/images")) {
        vipsImageExtensions.forEach { include("**/*.$it") }
        eachFile { relativePath = RelativePath(true, name) }
    }
    from(layout.projectDirectory.dir("src/test/resources/images")) {
        vipsImageExtensions.forEach { include("**/*.$it") }
        eachFile { relativePath = RelativePath(true, name) }
    }
    into(vipsSeedDir)
}

val vipsEncodeSeeds = tasks.register("vipsEncodeSeeds") {
    val outDir = vipsEncodeSeedDir
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        // mode=0: raw frame header + 2x2 RGBA payload
        dir.resolve("encode-frame-2x2.bin").writeBytes(
            byteArrayOf(0, 0, 80, 1, 0, 2, 0, 0, 0, 2, 0, 0, 0) + ByteArray(16) { (it * 15).toByte() }
        )
        // mode=1: RGBA view 4x4 PNG/JPEG/WEBP/TIFF options
        dir.resolve("encode-view-4x4.bin").writeBytes(
            byteArrayOf(1, 5, 75, 1, 0, 3, 3, 0) + ByteArray(64) { (it * 7).toByte() }
        )
        // mode=2: multi-page TIFF 4x4 x2 frames
        dir.resolve("encode-multitiff-4x4.bin").writeBytes(
            byteArrayOf(2, 0, 128.toByte(), 0, 0, 3, 3, 1) + ByteArray(32) { (it * 11).toByte() }
        )
    }
}

val vipsBundleSeeds = tasks.register("vipsBundleSeeds") {
    val outDir = vipsBundleSeedDir
    outputs.dir(outDir)
    doLast {
        val dir = outDir.get().asFile
        dir.mkdirs()
        // Valid-shaped manifest + dummy payload (triggers EOF/corrupt XZ & traversal paths)
        val samples = listOf(
            "libvips.so.42\t4\n" to byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00),
            "../evil.dll\t3\n" to byteArrayOf(1, 2, 3, 4),
            "libglib-2.0.so.0\t-1\n" to byteArrayOf(0),
            "libgobject-2.0.so.0\tnot-a-number\n" to byteArrayOf(0)
        )
        samples.forEachIndexed { idx, (manifest, body) ->
            val m = manifest.toByteArray(Charsets.UTF_8)
            val hdr = byteArrayOf(((m.size ushr 8) and 0xFF).toByte(), (m.size and 0xFF).toByte())
            dir.resolve("bundle-$idx.bin").writeBytes(hdr + m + body)
        }
    }
}

fun registerVipsJazzerTask(
    name: String,
    targetClass: String,
    corpusDir: Provider<Directory>,
    seedDir: Provider<Directory>,
    seedTask: TaskProvider<*>,
    dictFile: File? = null,
    maxLen: Int = 524_288
) {
    tasks.register<JavaExec>(name) {
        group = "verification"
        description = "Run Jazzer against $targetClass"
        dependsOn(seedTask)

        classpath = fuzzSourceSet.runtimeClasspath
        mainClass.set("com.code_intelligence.jazzer.Jazzer")
        workingDir = layout.buildDirectory.dir("fuzz").get().asFile

        val duration = (findProperty("jpdfium.fuzz.duration") ?: "60s").toString()
        val fuzzDir = layout.buildDirectory.dir("fuzz").get().asFile
        args(
            "--target_class=$targetClass",
            "--instrumentation_includes=stirling.software.jpdfium.**",
            "--max_duration=$duration",
            "--reproducer_path=$fuzzDir/reproducers",
            "-timeout=60",
            "-max_len=$maxLen",
            "-report_slow_units=5",
            "-use_value_profile=1",
            "-entropic_scale_per_exec_time=1",
            "-artifact_prefix=$fuzzDir/artifacts/"
        )
        if (dictFile != null && dictFile.isFile) {
            args("-dict=${dictFile.absolutePath}")
        }
        findProperty("jpdfium.fuzz.seed")?.let { args("-seed=$it") }
        args(corpusDir.get().asFile.absolutePath, seedDir.get().asFile.absolutePath)

        jvmArgs(
            "--enable-native-access=ALL-UNNAMED",
            "-Djava.awt.headless=true",
            "-Djpdfium.image.max_pixels=1000000",
            "-Djpdfium.image.max_dimension=1024",
            "-Djpdfium.image.max_frames=16",
            "-Djpdfium.image.max_aggregate_pixels=2000000",
            "-Xmx2g",
            "-XX:+HeapDumpOnOutOfMemoryError",
            "-XX:HeapDumpPath=${fuzzDir.absolutePath}/heapdump.hprof",
            "-XX:+ExitOnOutOfMemoryError"
        )

        environment("VIPS_WARNING", "0")
        environment("VIPS_CONCURRENCY", "1")
        environment("VIPS_DISC_THRESHOLD", "10m")

        doFirst {
            fuzzDir.resolve("reproducers").mkdirs()
            fuzzDir.resolve("artifacts").mkdirs()
            corpusDir.get().asFile.mkdirs()
        }
    }
}

registerVipsJazzerTask(
    "fuzzVips",
    "stirling.software.jpdfium.vips.fuzz.VipsFuzzTarget",
    vipsCorpusDir,
    vipsSeedDir,
    vipsCorpus,
    vipsDict
)

registerVipsJazzerTask(
    "fuzzVipsEncode",
    "stirling.software.jpdfium.vips.fuzz.VipsEncodeFuzzTarget",
    vipsEncodeCorpusDir,
    vipsEncodeSeedDir,
    vipsEncodeSeeds,
    null,
    65_536
)

registerVipsJazzerTask(
    "fuzzVipsBundle",
    "stirling.software.jpdfium.vips.VipsBundleFuzzTarget",
    vipsBundleCorpusDir,
    vipsBundleSeedDir,
    vipsBundleSeeds,
    null,
    65_536
)

// Run: ./gradlew :jpdfium-vips:vipsSmokeTest -Pjpdfium.testNatives=<platform> -Pjpdfium.testVipsNatives=vips-<platform>
// Functional smoke of the bundled vips natives: renders a real PDF through the
// production NativeLoader path and encodes it to every major format (HEIF,
// HEIC, AVIF, JXL, PNG, JPEG, WEBP, TIFF), verifying each round-trips. The
// PDFium natives come from the jpdfium api dependency (resolved via
// -Pjpdfium.testNatives); the vips natives come from the testRuntimeOnly dep
// above.
tasks.register<Test>("vipsSmokeTest") {
    group = "verification"
    description = "Smoke test the bundled vips natives: render a PDF to every major image format"
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    systemProperty("jpdfium.vips.smoke", "true")
    filter { includeTestsMatching("*VipsSmokeTest") }
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    maxHeapSize = "2g"
    testLogging {
        events("passed", "skipped", "failed", "standardOut", "standardError")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = true
        showCauses = true
    }
}
