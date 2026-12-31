plugins { id("com.android.application") }

val ghRepo = System.getenv("GITHUB_REPOSITORY")?.takeIf { it.isNotBlank() } ?: "atmik-yoga-fitness/MyLive"
val ghRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
  namespace = "com.mylive"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.mylive"
    minSdk = 26
    targetSdk = 35
    versionCode = ghRun + 1
    versionName = "3.5.$ghRun"
    buildConfigField("String", "REPO", "\"$ghRepo\"")
  }

  androidResources {
    noCompress += "tflite"
  }

  buildFeatures {
    buildConfig = true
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
  implementation("com.google.android.gms:play-services-auth:21.3.0")
  implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
  implementation("com.github.pedroSG94.RootEncoder:library:2.8.2")
  implementation("androidx.media3:media3-exoplayer:1.11.1")
  implementation("androidx.media3:media3-exoplayer-rtsp:1.11.1")
  implementation("com.google.mlkit:face-detection:16.1.7")
  implementation("com.google.ai.edge.litert:litert:1.4.1")
  implementation("com.google.zxing:core:3.5.3")
}
