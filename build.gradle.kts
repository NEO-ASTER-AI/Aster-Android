plugins {
    id("com.android.application") version "9.0.0"
}

android {
    namespace = "ai.aster.remote"
    compileSdk = 36
    defaultConfig {
        applicationId = "io.github.neoasterai.aster"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
}
