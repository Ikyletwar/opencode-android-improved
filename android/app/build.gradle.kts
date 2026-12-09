import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

/**
 * Release signing is local-only. `keystore.properties` is gitignored and points at a keystore kept
 * outside the repository, so wiping the working tree cannot destroy the upload key. A missing file
 * leaves the release build unsigned rather than failing, which keeps CI able to assemble artifacts.
 */
val keystoreProperties = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
val hasReleaseKey = keystoreProperties.getProperty("storeFile") != null

android {
    namespace = "dev.ikyletwar.opencode"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.ikyletwar.opencode"
        minSdk = 29
        targetSdk = 35
        versionCode = 8
        versionName = "0.2.3"

        // Chaquopy requires abiFilters, which is mutually exclusive with `splits.abi`
        // in AGP 8. The Python runtime ships arm64-v8a only, so the APK is arm64-only.
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // Shrinks the Kotlin/Java side only; the ~217 MB engine is a native library
            // and is untouched, so expect a few MB off the APK, not tens.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasReleaseKey) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    // The engine binary is shipped as a native library so Android extracts it to
    // nativeLibraryDir, the only exec-allowed location since API 29.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }

    // Unit tests in this module exercise code that calls `android.util.Log`; without
    // this the stub throws "Method i not mocked" instead of returning.
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

/**
 * Python code interpreter (Chaquopy).
 *
 * Python 3.11 as requested. Only the packages needed by the `python_*` MCP tools
 * are bundled; the interpreter itself is arm64-v8a only, matching `abiFilters`.
 */
chaquopy {
    defaultConfig {
        version = "3.11"
        pip {
            install("python-docx")
            install("openpyxl")
            install("python-pptx")
            install("fpdf2")
            install("pypdf")
            install("sympy")
            install("numpy")
            install("tabulate")
            install("python-dateutil")
            install("matplotlib")
            install("pillow")
            install("qrcode")
            install("requests")
            install("beautifulsoup4")
            install("markdown")
        }
    }
}

dependencies {
    implementation(project(":core:engine"))
    implementation(project(":core:design"))
    implementation(project(":core:common"))
    implementation(project(":core:api"))

    // Declared directly: `implementation` in :core:engine does not expose
    // coroutines to consumers, and the activity uses CoroutineScope and Flow.
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Article extraction for the web_* tools: Jsoup parses the page, the registry
    // turns the chosen container into Markdown. Small and reflection-free.
    implementation("org.jsoup:jsoup:1.18.3")

    // Compose host for the activity. Versions come from the BOM that :core:design
    // exports, so they stay aligned with the design system.
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")

    // FileProvider for opening and sharing generated Python output.
    implementation("androidx.core:core-ktx:1.13.1")

    testImplementation("junit:junit:4.13.2")
    // The API DTOs are @Serializable; decoding them in a test needs the runtime on
    // the test classpath, which `implementation` in :core:api does not expose.
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    // `EngineConfigStore` writes through `org.json`, which is a stub in the mockable
    // android.jar. The mockable jar sits last on the test classpath, so the real
    // implementation here is what runs — otherwise every assertion about the file
    // the app wrote would be vacuous.
    testImplementation("org.json:json:20240303")
}
