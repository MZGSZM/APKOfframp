plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// The version sits in gradle.properties. The Release workflow passes -PofframpVersion=1.2.0-rc1 from the git tag.
val offrampVersion: String = providers.gradleProperty("offrampVersion").get()

// 1.2.0-rc1 is 100200001 and 1.2.0 is 100200099, so each candidate and then the full release counts as an update.
// tools/check_release_apk.sh works out the same number. Change both together.
fun versionCodeOf(name: String): Int {
    val parts = Regex("""(\d+)\.(\d{1,3})\.(\d{1,3})(?:-rc([1-9]|[1-8]\d|9[0-8]))?""").matchEntire(name)
    val (major, minor, patch, rc) = requireNotNull(parts) { "Version must look like 1.2.0 or 1.2.0-rc1, got $name" }.destructured
    return (major.toInt() * 1_000_000 + minor.toInt() * 1_000 + patch.toInt()) * 100 + rc.ifEmpty { "99" }.toInt()
}

// Release signing comes from environment variables set by the release workflow.
// Without them the release build is left unsigned, which is fine for CI.
val keystorePath: String? = System.getenv("OFFRAMP_KEYSTORE")
val hasSigning = !keystorePath.isNullOrBlank() && file(keystorePath).exists()

android {
    namespace = "com.mzgszm.apkofframp"
    // Compose 1.13 needs the 37.1 APIs at compile time. targetSdk below is separate and stays at 37.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.mzgszm.apkofframp"
        minSdk = 26
        targetSdk = 37
        versionCode = versionCodeOf(offrampVersion)
        versionName = offrampVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = file(keystorePath!!)
                storePassword = System.getenv("OFFRAMP_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("OFFRAMP_KEY_ALIAS")
                keyPassword = System.getenv("OFFRAMP_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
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
        // Unit tests inherit the environment, so COPYPARTY_PYTHON and REQUIRE_COPYPARTY reach the copyparty tests.
        unitTests.isReturnDefaultValues = true
        // Puts the reason of a failed test in the CI log, not only in the report.
        unitTests.all { it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.work.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
