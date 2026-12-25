plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.android)
}

android {
  namespace = "com.example.meetingrecording.data"
  compileSdk = 36
  defaultConfig {
    minSdk = 26
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  testOptions {
    unitTests.isReturnDefaultValues = true
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  api(project(":domain"))
  implementation(libs.androidx.core.ktx)
  implementation(libs.kotlinx.coroutines.android)
  // tar.bz2 解压（offline X-ASR 官方归档）
  implementation("org.apache.commons:commons-compress:1.27.1")
  // 流式/离线 X-ASR（sherpa-onnx）
  implementation(libs.sherpa.onnx.android)
  // Standalone LiteRT（后续 Diar 接入）；勿与 play-services-litert 同 variant 混用
  implementation("com.google.ai.edge.litert:litert:2.4.1")
  implementation("com.google.ai.edge.litert:litert-gpu:2.4.1")
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  // 本地单测使用真实 org.json（Android 运行时自带，无需 APK 依赖）
  testImplementation("org.json:json:20180813")
}
