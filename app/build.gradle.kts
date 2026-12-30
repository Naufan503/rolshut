plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

android {
    namespace = "com.olahvideo"
    compileSdk = 35
    defaultConfig { applicationId = "com.olahvideo"; minSdk = 29; targetSdk = 35; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val m = "1.5.1"
    implementation("androidx.media3:media3-exoplayer:$m")
    implementation("androidx.media3:media3-ui:$m")
    implementation("androidx.media3:media3-effect:$m")
    implementation("androidx.media3:media3-transformer:$m")
    implementation("androidx.media3:media3-common:$m")
}
