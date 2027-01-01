plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The GitHub repository that hosts the store, e.g. "username/xq55-mybox".
// GitHub Actions sets GITHUB_REPOSITORY automatically; set STORE_REPO to override.
val storeRepo: String = System.getenv("STORE_REPO")
    ?: System.getenv("GITHUB_REPOSITORY")
    ?: "OWNER/xq55-mybox"
val storeBranch: String = System.getenv("STORE_BRANCH") ?: "main"
// GitHub Pages address of the store repository, e.g. https://username.github.io/xq55-mybox/
val storePages: String = storeRepo.split("/").let { (owner, name) ->
    "https://${owner.lowercase()}.github.io/$name/"
}
val buildNumber: Int = (System.getenv("STORE_VERSION_CODE") ?: "1").toInt()

android {
    namespace = "com.xq55.mybox"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "com.xq55.mybox"
        minSdk = 29
        targetSdk = 37
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        // The list is read from GitHub Pages, which caches it and is made for many visitors.
        // raw.githubusercontent.com is only the fallback when Pages cannot be reached.
        buildConfigField("String", "INDEX_URL", "\"${storePages}apps.json\"")
        buildConfigField(
            "String", "FALLBACK_INDEX_URL",
            "\"https://raw.githubusercontent.com/$storeRepo/$storeBranch/repo/apps.json\""
        )
    }

    val keystorePath: String? = System.getenv("STORE_KEYSTORE_FILE")
    val hasKeystore = keystorePath != null && file(keystorePath).exists()

    signingConfigs {
        if (hasKeystore) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("STORE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("STORE_KEY_ALIAS")
                keyPassword = System.getenv("STORE_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without a configured key, fall back to the debug key so the build still works.
            signingConfig = signingConfigs.getByName(if (hasKeystore) "release" else "debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2")
            it.systemProperty("shots.dir", layout.buildDirectory.dir("shots").get().asFile.absolutePath)
        }
    }
    // From minSdk 28 on, code is stored uncompressed by default, which doubles the download.
    packaging { dex { useLegacyPackaging = true } }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.work:work-runtime-ktx:2.10.2")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Screenshots of the store in Arabic/English and light/dark (see ScreensTest).
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}
