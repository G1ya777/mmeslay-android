import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1

android {
    namespace = "com.g1ya777.mmeslay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.g1ya777.mmeslay"
        minSdk = 23 // Android 6.0
        targetSdk = 34
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        // 32-bit is for older phones; there are no x86 phones worth the extra size.
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }

    signingConfigs {
        // One fixed key, so a new build installs over the old one and keeps the notes.
        create("app") {
            storeFile = file("signing.p12")
            storeType = "PKCS12"
            storePassword = "mmeslay"
            keyAlias = "mmeslay"
            keyPassword = "mmeslay"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false // sherpa-onnx finds its Kotlin classes by name
            signingConfig = signingConfigs.getByName("app")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint { abortOnError = false }
}

// ---- Speech engine and models: too big for Git, so they are downloaded and checked ----

data class Download(val url: String, val sha256: String)

val models = "https://github.com/G1ya777/Mmeslay-streaming/releases/download/v1.0"
val accurateZip = Download(
    "$models/Mmeslay-streaming-mix0.5_c64_l256.zip",
    "a73ace01e0d086ec1e82814d3bd6a4621bc2d505dabb83f246a1268fa8ead35a",
)
val lowLatencyZip = Download(
    "$models/Mmeslay-streaming-adapt_mix0.5.zip",
    "55d38d6b1ad0f05d2ed0bb418dc145c4ed674050384e946f9289b9bb8eec7a09",
)
val engine = Download(
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.6/sherpa-onnx-1.13.6.aar",
    "0012d9a28f15bd6fb966b62b70a75da3990512fdccce28b83098248ce4be1698",
)

val downloads = rootProject.file("downloads")
val modelDir = file("src/main/assets/model")
val engineFile = File(downloads, "sherpa-onnx.aar")

fun sha256(f: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    f.inputStream().use { input ->
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun fetch(d: Download, to: File): File {
    if (to.exists() && sha256(to) == d.sha256) return to
    to.parentFile.mkdirs()
    println("Downloading ${d.url}")
    URI(d.url).toURL().openStream().use { input -> to.outputStream().use { input.copyTo(it) } }
    val got = sha256(to)
    check(got == d.sha256) { "${to.name} has checksum $got instead of ${d.sha256}" }
    return to
}

fun unpack(zip: File, names: Map<String, String>) = ZipFile(zip).use { z ->
    val files = z.entries().toList().filter { !it.isDirectory }.associateBy { it.name.substringAfterLast('/') }
    for ((from, to) in names) {
        val entry = checkNotNull(files[from]) { "$from is not in ${zip.name}" }
        val out = File(modelDir, to)
        z.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
    }
}

val fetchModels by tasks.registering {
    description = "Downloads the speech engine and the Kabyle models."
    outputs.upToDateWhen { false }
    doLast {
        fetch(engine, engineFile)
        modelDir.mkdirs()
        unpack(
            fetch(accurateZip, File(downloads, "c64.zip")),
            mapOf(
                "encoder.int8.onnx" to "encoder-c64.int8.onnx",
                "decoder.onnx" to "decoder.onnx",
                "joiner.int8.onnx" to "joiner.int8.onnx",
                "lm.int8.onnx" to "lm.int8.onnx",
                "tokens.txt" to "tokens.txt",
            ),
        )
        // Same weights with a smaller step; every other file is identical.
        unpack(
            fetch(lowLatencyZip, File(downloads, "c32.zip")),
            mapOf("encoder.int8.onnx" to "encoder-c32.int8.onnx"),
        )
        // The app unpacks the models again when this changes.
        File(modelDir, "version.txt").writeText((accurateZip.sha256 + lowLatencyZip.sha256).hashCode().toUInt().toString(16))
    }
}

tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchModels) }

dependencies {
    implementation(files(engineFile) { builtBy(fetchModels) })
    testImplementation("junit:junit:4.13.2")
}
