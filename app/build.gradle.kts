import java.util.Properties
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.kevinzonda.paseo"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.kevinzonda.paseo"
        minSdk = 34
        targetSdk = 37
        versionCode = 46
        versionName = "0.42.4"
        listOf(
            "PN_FIREBASE_PROJECT_ID", "PN_FIREBASE_APP_ID", "PN_FIREBASE_API_KEY",
            "PN_FIREBASE_SENDER_ID", "PN_EXPO_PROJECT_ID",
        ).forEach { key ->
            val value = providers.gradleProperty(key).orElse("").get()
            require(value.matches(Regex("[A-Za-z0-9_.:-]*"))) { "Invalid $key" }
            buildConfigField("String", key, "\"$value\"")
        }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val localSigning = providers.gradleProperty("signingFile").orNull?.let { path ->
        val props = Properties().apply { file(path).inputStream().use { load(it) } }
        signingConfigs.create("localRelease") {
            storeFile = file(path).parentFile.resolve(props.getProperty("storeFile"))
            storePassword = props.getProperty("storePassword")
            keyAlias = props.getProperty("keyAlias")
            keyPassword = props.getProperty("keyPassword")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            signingConfig = localSigning
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("benchmark") {
            initWith(getByName("release"))
            applicationIdSuffix = ".benchmark"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    sourceSets.getByName("test").resources.srcDir("src/main/res")
    buildFeatures { compose = true; buildConfig = true }
    packaging.resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF","META-INF/INDEX.LIST")
}
dependencies {
    implementation("com.google.firebase:firebase-messaging:25.0.1")
    implementation("androidx.camera:camera-camera2:1.6.0")
    implementation("androidx.camera:camera-lifecycle:1.6.0")
    implementation("androidx.camera:camera-view:1.6.0")
    implementation("io.github.itoseo:coui:17.0.2")
    implementation("androidx.activity:activity-compose:1.12.3")
    implementation("androidx.window:window:1.5.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.compose.foundation:foundation:1.13.0")
    implementation("androidx.compose.animation:animation:1.13.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.crypto.tink:tink-android:1.18.0")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("org.signal.forks:noise-java:0.1.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains:markdown:0.7.17")
    implementation("dev.snipme:highlights:1.0.0")
    implementation("io.coil-kt.coil3:coil-compose-core:3.7.0")
    implementation("io.coil-kt.coil3:coil-gif:3.7.0")
    implementation("io.coil-kt.coil3:coil-svg:3.7.0")
    implementation("androidx.media3:media3-exoplayer:1.9.0")
    implementation("org.jsoup:jsoup:1.24.1")
    implementation(files("libs/AndroidMath-v1.1.0.aar"))
    implementation("io.github.zxing-cpp:android:3.2.2")
    implementation("com.google.zxing:core:3.5.3")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.13.0")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.13.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}

// Keep the single-module app's transport, protocol and storage independent of screens.
val checkCoreImports by tasks.registering {
    group = "verification"
    description = "Check that core Kotlin sources do not import app screens or PaseoModel."
    val sources = fileTree("src/main/java/com/kevinzonda/paseo/core") { include("**/*.kt") }
    inputs.files(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    doLast {
        val forbidden = Regex("""^\s*import\s+com\.kevinzonda\.paseo\.(?:(?:feature|navigation|design|ui)\.|PaseoModel\b)""")
        val violations = sources.files.flatMap { source ->
            source.readLines().mapIndexedNotNull { index, line ->
                if (forbidden.containsMatchIn(line)) "${source.name}:${index + 1} $line" else null
            }
        }
        check(violations.isEmpty()) { violations.sorted().joinToString("\n") }
    }
}

tasks.named("check") { dependsOn(checkCoreImports) }

// A new or updated runtime artifact needs a license review before it ships.
val checkReleaseNotices by tasks.registering {
    group = "verification"
    val inventory = layout.projectDirectory.file("src/main/assets/notices/runtime.txt")
    val artifacts = configurations.named("releaseRuntimeClasspath").flatMap {
        it.incoming.artifacts.resolvedArtifacts
    }.map { files -> files.map { it.id.componentIdentifier.displayName }.sorted() }
    inputs.file(inventory)
    inputs.property("coordinates", artifacts)
    doLast {
        val reviewed = inventory.asFile.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.toSet()
        val actual = artifacts.get().toSet()
        check(actual == reviewed) {
            "Update notices/runtime.txt after reviewing licenses. Added: ${actual - reviewed}. Removed: ${reviewed - actual}"
        }
    }
}
tasks.named("check") { dependsOn(checkReleaseNotices) }

// Keep the repository and offline reader on the same policy text. Google SDK AARs
// carry additional third-party notices outside assets, so collect those explicitly.
abstract class GenerateLegalAssets : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val documents: ConfigurableFileCollection

    @get:InputFiles @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val libraries: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val dir = output.dir("legal").get().asFile
        dir.mkdirs()
        documents.forEach { it.copyTo(dir.resolve(it.name), overwrite = true) }
        val notices = linkedMapOf<String, MutableList<String>>()
        for (library in libraries.sortedBy { it.name }) {
            ZipFile(library).use { zip ->
                val entry = zip.getEntry("third_party_licenses.txt") ?: return@use
                val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                if (text.isNotBlank()) notices.getOrPut(text) { mutableListOf() }.add(library.name)
            }
        }
        dir.resolve("sdk-notices.txt").bufferedWriter().use { writer ->
            for ((text, sources) in notices) {
                writer.appendLine(sources.joinToString()).appendLine().appendLine(text).appendLine()
            }
        }
    }
}

tasks.withType<Test>().configureEach {
    inputs.property("liveDaemon", providers.environmentVariable("PN_FIXTURE").orElse(""))
    inputs.property("demoScenes", providers.environmentVariable("PN_DEMO").orElse(""))
    inputs.property("liveRelay", providers.environmentVariable("PN_RELAY").orElse(""))
    outputs.upToDateWhen { System.getenv("PN_FIXTURE") != "1" && System.getenv("PN_RELAY") != "1" }
}

// Keep the legacy ui("…") lookup independent of XML order. Static resource references
// allow the Android resource shrinker to follow the same index as the runtime.
abstract class GenerateUiCatalog : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val strings: RegularFileProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val parser = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }.newDocumentBuilder()
        val nodes = parser.parse(strings.get().asFile).getElementsByTagName("string")
        val file = output.file("values/ui_catalog.xml").get().asFile
        file.parentFile.mkdirs()
        file.bufferedWriter().use { writer ->
            writer.appendLine("""<resources><string-array name="ui_catalog" translatable="false">""")
            for (i in 0 until nodes.length) {
                val name = nodes.item(i).attributes.getNamedItem("name").nodeValue
                if (name.startsWith("ui_")) writer.appendLine("    <item>@string/$name</item>")
            }
            writer.appendLine("</string-array></resources>")
        }
    }
}

androidComponents.onVariants { variant ->
    val legal = tasks.register<GenerateLegalAssets>("generate${variant.name.replaceFirstChar { it.uppercase() }}LegalAssets") {
        for (name in listOf("PRIVACY", "TERMS", "SECURITY")) {
            documents.from(rootProject.file("$name.md"), rootProject.file("$name.zh-CN.md"))
        }
        libraries.from(variant.runtimeConfiguration.incoming.artifacts.artifactFiles.filter { it.extension == "aar" })
    }
    variant.sources.assets?.addGeneratedSourceDirectory(legal, GenerateLegalAssets::output)
    val index = tasks.register<GenerateUiCatalog>("generate${variant.name.replaceFirstChar { it.uppercase() }}UiCatalog") {
        strings.set(layout.projectDirectory.file("src/main/res/values/strings.xml"))
    }
    variant.sources.res?.addGeneratedSourceDirectory(index, GenerateUiCatalog::output)
}
