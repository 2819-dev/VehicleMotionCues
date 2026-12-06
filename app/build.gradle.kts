plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vmc.motioncues"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vmc.motioncues"
        minSdk = 30          // Android 11 – oldest Android the Lenovo Tab P11 family runs
        targetSdk = 35
        // Bump both for every release: pushing a new versionName to the default branch makes
        // GitHub Actions publish it as a Release, which installed apps pick up as an update.
        versionCode = 4
        versionName = "1.3"
        buildConfigField("String", "UPDATE_URL",
            "\"https://api.github.com/repos/2819-dev/VehicleMotionCues/releases/latest\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // A fixed key kept in the repo so every build can be installed over the previous one.
        // This app is sideloaded only; it is not a Play Store key.
        create("sideload") {
            storeFile = rootProject.file("keystore/sideload.jks")
            storePassword = "motioncues"
            keyAlias = "motioncues"
            keyPassword = "motioncues"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("sideload")
        }
        debug {
            signingConfig = signingConfigs.getByName("sideload")
            // Debug builds read updates from a local test server (the emulator reaches the
            // host computer at 10.0.2.2), so the update flow can be tested end to end.
            buildConfigField("String", "UPDATE_URL", "\"http://10.0.2.2:8765/releases/latest\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.systemProperty("screenshots.dir", rootProject.file("screenshots").absolutePath) }
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.google.android.gms:play-services-location:21.3.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core-ktx:1.6.1")
    testImplementation("androidx.work:work-testing:2.9.1")
}
