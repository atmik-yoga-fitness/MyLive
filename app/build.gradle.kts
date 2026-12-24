plugins { id("com.android.application") }
android {
  namespace = "com.mylive"
  compileSdk = 36
  defaultConfig { applicationId = "com.mylive"; minSdk = 26; targetSdk = 35; versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt() + 1; versionName = "1.6"
    buildConfigField("String", "REPO", "\"${System.getenv("GITHUB_REPOSITORY") ?: ""}\"")
  }
  buildFeatures { buildConfig = true }
  signingConfigs { create("mine") {
    storeFile = rootProject.file("key.p12"); storeType = "pkcs12"
    storePassword = System.getenv("KEYPASS"); keyPassword = System.getenv("KEYPASS"); keyAlias = "key"
  } }
  buildTypes { getByName("debug") { signingConfig = signingConfigs.getByName("mine") } }
}
dependencies { implementation("com.google.android.gms:play-services-auth:21.3.0")
  implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
  implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
  implementation("androidx.media3:media3-exoplayer:1.11.1")
  implementation("androidx.media3:media3-exoplayer-rtsp:1.11.1")
}
