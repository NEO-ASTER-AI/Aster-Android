plugins {
    id("com.android.application") version "9.0.0"
}

val signingTestDirectory = providers.gradleProperty("aster.signingTestDirectory")
if (signingTestDirectory.isPresent) {
    layout.buildDirectory.set(file(signingTestDirectory.get()))
}
val buildSignedRelease = providers.gradleProperty("aster.signRelease").orNull == "true"

android {
    namespace = "ai.aster.remote"
    compileSdk = 36
    if (buildSignedRelease) {
        fun required(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
            ?: error("Missing Android signing input $name")
        val upload = signingConfigs.create("upload") {
            storeFile = file(required("ASTER_KEYSTORE"))
            keyAlias = required("ASTER_KEY_ALIAS")
            storePassword = required("ASTER_STORE_PASSWORD")
            keyPassword = required("ASTER_KEY_PASSWORD")
            enableV2Signing = true
            enableV3Signing = true
        }
        buildTypes.getByName("release").signingConfig = upload
    }
    defaultConfig {
        applicationId = "io.github.neoasterai.aster"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
}
