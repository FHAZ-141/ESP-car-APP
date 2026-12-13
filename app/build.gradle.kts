plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.esp32s3.car"
    compileSdk = 35

    defaultConfig {
        // 正式座舱包名（交接说明 §1：正式包 com.esp32s3.car；实验包 com.esp32car.rc 不得启用）。
        // 源码命名空间、AndroidManifest 均为 com.esp32s3.car，此处原先误留实验包 id，v2.3.0 改正。
        applicationId = "com.esp32s3.car"
        minSdk = 26
        targetSdk = 35
        // 兜底值与固件 FW_VERSION_CODE/STR 对齐（CI 会用 APP_VERSION_CODE/APP_VERSION_NAME 覆盖）。
        versionCode = System.getenv("APP_VERSION_CODE")?.toIntOrNull() ?: 263
        versionName = System.getenv("APP_VERSION_NAME") ?: "2.3.2-rc40"
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("KEYSTORE_PATH") ?: "esp32car_release.jks"
            if (file(ksPath).exists()) {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASS") ?: ""
                keyAlias = System.getenv("KEY_ALIAS") ?: "esp32car"
                keyPassword = System.getenv("KEY_PASS") ?: ""
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    // 纯 JVM 单元测试（B-001 MIDI 选轨回归等），不需要模拟器/真机
    testImplementation("junit:junit:4.13.2")
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material3.adaptive:adaptive:1.1.0")
    implementation("androidx.window:window:1.3.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}

// 单元测试失败时把断言信息打到 stdout，方便 CI 日志/注解直接看到期望值与实际值
tasks.withType<Test>().configureEach {
    testLogging {
        events("failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = true
        showExceptions = true
    }
}
