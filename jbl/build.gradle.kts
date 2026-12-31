plugins { id("com.android.application") }

val ghRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
  namespace = "com.mylive.jbl"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.mylive.jbl"
    minSdk = 26
    targetSdk = 35
    versionCode = ghRun + 1
    versionName = "3.6.$ghRun"
  }

  signingConfigs {
    create("mine") {
      storeFile = rootProject.file("key.p12")
      storeType = "pkcs12"
      storePassword = System.getenv("KEYPASS")
      keyPassword = System.getenv("KEYPASS")
      keyAlias = "key"
    }
  }

  buildTypes {
    getByName("debug") {
      signingConfig = signingConfigs.getByName("mine")
      isDebuggable = true
    }
  }
}

dependencies {
  implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
  implementation("androidx.media3:media3-exoplayer:1.11.1")
}
