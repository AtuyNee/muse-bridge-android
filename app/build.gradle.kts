plugins {
    alias(libs.plugins.android.application)
}

// Optional persistent debug keystore for maintainers testing on a real phone. The Gradle property
// wins over the environment variable; blank counts as unset. When unset, AGP's default
// ~/.android/debug.keystore is used, so CI and contributors are unaffected. Never commit a keystore.
fun localSetting(property: String, env: String): String? =
    (providers.gradleProperty(property).orNull ?: providers.environmentVariable(env).orNull)
        ?.takeIf { it.isNotBlank() }

val debugKeystore = localSetting("museBridgeDebugKeystore", "MUSE_BRIDGE_DEBUG_KEYSTORE")

android {
    namespace = "io.github.atuynee.musebridge"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.atuynee.musebridge"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.2.3"
    }

    if (debugKeystore != null) {
        signingConfigs.getByName("debug") {
            storeFile = file(debugKeystore)
            storePassword = localSetting("museBridgeDebugStorePassword", "MUSE_BRIDGE_DEBUG_STORE_PASSWORD") ?: "android"
            keyAlias = localSetting("museBridgeDebugKeyAlias", "MUSE_BRIDGE_DEBUG_KEY_ALIAS") ?: "androiddebugkey"
            keyPassword = localSetting("museBridgeDebugKeyPassword", "MUSE_BRIDGE_DEBUG_KEY_PASSWORD") ?: "android"
        }
    }

    buildTypes {
        debug {
            // Signed with the AGP default debug key, or the persistent keystore above when set.
            // No keystore lives in the public repo.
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
