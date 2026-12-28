plugins { id("com.android.application") }

android {
    namespace = "com.iosmaps.beacontest"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "com.iosmaps.beacontest"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        // Where the log lines go. Not in the source: pass -PlogUrl=..., without it nothing is sent.
        buildConfigField("String", "LOG_URL", "\"${providers.gradleProperty("logUrl").getOrElse("")}\"")
    }
    buildFeatures { buildConfig = true }
}
