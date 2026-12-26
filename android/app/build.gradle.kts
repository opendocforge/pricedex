import java.net.URI
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "fr.pepite.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "fr.pepite.app"
        minSdk = 26
        targetSdk = 36
        // Toujours croissant pour que chaque APK s'installe par-dessus le précédent : la CI le
        // calcule à partir de la date du commit (PRICEDEX_VERSION_CODE) ; 22 en build local.
        versionCode = providers.environmentVariable("PRICEDEX_VERSION_CODE").orNull?.toIntOrNull() ?: 22
        versionName = "0.20.0" // keep equal to [workspace.package] version in Cargo.toml
        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    // Clé de production lue hors du dépôt (variables d'environnement ou ~/.gradle/gradle.properties).
    // Sans elle, l'APK release est signé avec la clé de debug : installable pour les tests,
    // mais refusé par le Play Store.
    val releaseKeystore = providers.gradleProperty("PRICEDEX_KEYSTORE_PATH")
        .orElse(providers.environmentVariable("PRICEDEX_KEYSTORE_PATH"))
        .orNull
    fun signingSecret(name: String): String? =
        providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = signingSecret("PRICEDEX_KEYSTORE_PASSWORD")
                keyAlias = signingSecret("PRICEDEX_KEY_ALIAS")
                keyPassword = signingSecret("PRICEDEX_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (releaseKeystore != null) {
                signingConfigs.getByName("release")
            } else {
                logger.warn("PRICEDEX_KEYSTORE_PATH absent : APK release signé avec la clé de debug (non publiable).")
                signingConfigs.getByName("debug")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    buildFeatures {
        compose = true
        // BuildConfig.VERSION_NAME sert au User-Agent des appels réseau.
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.core:core-ktx:1.20.0")

    // WorkManager for periodic background price sync & native local price-alert notifications
    implementation("androidx.work:work-runtime-ktx:2.12.0")

    // JNA runtime required by Mozilla UniFFI Kotlin bindings
    implementation("net.java.dev.jna:jna:5.19.1@aar")

    // Coil for async card artwork loading & disk caching
    implementation("io.coil-kt:coil-compose:2.7.0")

    // CameraX for real-time 60fps card scanning & pre-grading centering overlay
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")

    // ML Kit on-device live Barcode/QR + Latin Text OCR (100% offline)
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("com.google.mlkit:text-recognition:16.0.1")
    // Modèle japonais embarqué (hors ligne) : lit les noms en kana/kanji des cartes JP.
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")

    // ZXing Core for generating scannable QR codes in Trade Mode
    implementation("com.google.zxing:core:3.5.4")

    // Tests unitaires JVM (logique pure : formatage, rangement des extensions) : gradle testDebugUnitTest
    testImplementation("junit:junit:4.13.2")
    // Tests d'écran sans téléphone : Compose tourne sur la JVM grâce à Robolectric.
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation(composeBom)
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Catalogue des cartes embarqué (assets/pricedex-catalog.db) : décrit par catalog/catalog.lock à la
// racine du dépôt, rangé dans la branche « catalogue ». S'il manque, ou s'il n'a pas la bonne
// empreinte, il est téléchargé et vérifié (SHA-256) avant la construction.
val fetchCatalog by tasks.registering {
    val lockFile = rootProject.file("../catalog/catalog.lock")
    val target = file("src/main/assets/pricedex-catalog.db")
    inputs.file(lockFile)
    outputs.file(target)
    doLast {
        val lock = lockFile.readLines()
            .filter { '=' in it && !it.startsWith("#") }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        val expected = lock.getValue("sha256")
        fun sha256(f: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        if (target.exists() && sha256(target) == expected) return@doLast
        val url = listOf("https://raw.githubusercontent.com", lock.getValue("repo"), lock.getValue("branch"), lock.getValue("tag"), lock.getValue("file"))
            .joinToString("/")
        logger.lifecycle("Téléchargement du catalogue : $url")
        val tmp = File(temporaryDir, "pricedex-catalog.db")
        URI(url).toURL().openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
        val got = sha256(tmp)
        check(got == expected) { "Empreinte inattendue pour $url : $got (attendu $expected)" }
        target.parentFile.mkdirs()
        tmp.copyTo(target, overwrite = true)
    }
}
tasks.named("preBuild") { dependsOn(fetchCatalog) }
