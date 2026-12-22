plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The cloud build passes the run number so each APK has a higher version code than the last.
fun env(name: String, default: String): String = (System.getenv(name) ?: default).trim()

android {
    namespace = "com.yumelabs.saathi"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.yumelabs.saathi"
        // 30 is the first Android version where an accessibility service can take screenshots.
        minSdk = 30
        targetSdk = 36
        versionCode = env("SAATHI_VERSION_CODE", "1").toInt()
        versionName = env("SAATHI_VERSION_NAME", "0.1.0-local")
    }

    signingConfigs {
        // A throwaway key that lives in the repo so every build has the SAME signature.
        // That lets a new APK install over the old one. It is not a store key.
        create("preview") {
            storeFile = rootProject.file("keystore/saathi-preview.p12")
            storePassword = "saathipreview"
            keyAlias = "saathipreview"
            keyPassword = "saathipreview"
            storeType = "pkcs12"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("preview")
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("preview")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
}
