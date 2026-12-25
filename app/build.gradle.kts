plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.atuynee.musebridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.atuynee.musebridge"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    buildTypes {
        debug {
            // Plain debug build; no pinned keystore in the public repo.
        }
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/DEPENDENCIES"
        }
    }
}

dependencies {
    // No AndroidX: the app uses framework APIs only, which keeps the APK
    // small and the dependency surface minimal.
    testImplementation(libs.junit)
}
