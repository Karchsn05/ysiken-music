import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.roborazzi)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// ABI split release paketleme isteklerinde etkin
val g6RequestedTasks = gradle.startParameter.taskNames.joinToString(" ")
val g6IsReleasePackagingRun = g6RequestedTasks.contains("release", ignoreCase = true) ||
    g6RequestedTasks.contains("bundle", ignoreCase = true)
// Y1 fail-closed yalnız release ARTEFAKTI üreten görevlerde devreye girer.
// lintRelease/testReleaseUnitTest/bundleDebug gibi görevler yanlışlıkla durmaz.
val releaseArtifactRequested = gradle.startParameter.taskNames.any { rawTask ->
    val task = rawTask.substringAfterLast(':')
    task == "assemble" || task == "build" || task == "bundle" ||
        task == "assembleRelease" || task == "bundleRelease" ||
        task == "packageRelease" || task == "installRelease" ||
        (task.startsWith("publish") && task.endsWith("ReleaseBundle"))
}
// RR-BUNDLE-FIX (AGP issue 402800800): AAB (bundle*) derlemelerinde splits KAPALI olmalı;
// aksi halde buildReleasePreBundle "Multiple shrunk-resources files found" ile düşer.
val isBundleBuild = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }

// RR-RELEASE-P0 / Y1 — release imza iskeleti: repo kökündeki (gitignore'lu)
// `keystore.properties` VARSA okunur ve `signingConfigs.release` oluşturulur.
// Release/bundle derlemesi istenip anahtar yoksa build FAIL-CLOSED olur; debug
// anahtarıyla yayın imzalamak KESİNLİKLE yasaktır. Keystore/parola repoya girmez.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.isFile) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.ysiken.music"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.ysiken.music"
        minSdk = 26
        // Android 17 / API 37 hedefi. Edge-to-edge/inset uyumu mevcut.
        targetSdk = 37
        versionCode = 7
        versionName = "1.0.3"
    }

    signingConfigs {
        if (keystorePropertiesFile.isFile) {
            val ksStoreFile = keystoreProperties.getProperty("storeFile")
            val ksStorePassword = keystoreProperties.getProperty("storePassword")
            val ksKeyAlias = keystoreProperties.getProperty("keyAlias")
            val ksKeyPassword = keystoreProperties.getProperty("keyPassword")
            if (!ksStoreFile.isNullOrBlank() && !ksStorePassword.isNullOrBlank() &&
                !ksKeyAlias.isNullOrBlank() && !ksKeyPassword.isNullOrBlank()
            ) {
                create("release") {
                    storeFile = rootProject.file(ksStoreFile)
                    storePassword = ksStorePassword
                    keyAlias = ksKeyAlias
                    keyPassword = ksKeyPassword
                }
            } else {
                logger.warn(
                    "keystore.properties mevcut ancak storeFile/storePassword/keyAlias/keyPassword " +
                        "eksik veya boş; release imzalaması ATLANDI (unsigned derleme sürer)."
                )
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isPseudoLocalesEnabled = true
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Y1 fail-closed: release/bundle isteğinde keystore yoksa build HATA verir.
            // Debug build'i etkilemez; debug anahtarıyla yayın imzası imkânsızdır.
            val releaseSigningConfig = signingConfigs.findByName("release")
            if (releaseSigningConfig != null) {
                signingConfig = releaseSigningConfig
            } else if (releaseArtifactRequested) {
                throw GradleException(
                    "Release signing is required: keystore.properties is missing or incomplete. " +
                        "Refusing to sign a release with the Android debug key.",
                )
            }
        }
    }

    // Splits yalnız APK paketlemede (assemble*Release); AAB (bundle*) derlemesinde kapalı.
    if (g6IsReleasePackagingRun && !isBundleBuild) {
        splits {
            abi {
                isEnable = true
                reset()
                // build_rust_core.ps1 yalnız arm64-v8a + x86_64 için libysiken_core.so üretir;
                // 32-bit (armeabi-v7a, x86) split APK'lar native lib taşımaz, bu yüzden dahil edilmez.
                include("arm64-v8a", "x86_64")
                isUniversalApk = true
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs("-Drobolectric.conscryptMode=OFF", "-Drobolectric.useConscrypt=false", "-Duser.language=en", "-Duser.country=US", "-Dokhttp.platform=jdk9")
            // WP-01: kaynak okuyan testler proje kökünü taşınabilir biçimde çözer.
            it.systemProperty("ysiken.project.root", rootProject.projectDir.absolutePath)
            it.forkEvery = 40
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/NOTICE.md"
            excludes += "/META-INF/LICENSE.md"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.navigation.compose)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.datasource.okhttp)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.coil.compose)
    implementation(libs.androidx.palette)
    implementation(libs.jaudiotagger)

    implementation(libs.backdrop)
    implementation(libs.mqtt)

    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}
