plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 検証用の ABI。製品も debug も arm64-v8a だけを積む（ADR 0013）。
// 層3e（エミュレータ）は x86_64 を要るので、そのときだけ
// `-Phatsu.abis=arm64-v8a,x86_64` で広げる。この口は **debug にだけ効く**。
// release は下の buildTypes で arm64-v8a に固定してある（ADR 0016）。
val hatsuAbis: List<String> = (project.findProperty("hatsu.abis") as String?)
    ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
    ?.takeIf { it.isNotEmpty() }
    ?: listOf("arm64-v8a")

android {
    namespace = "net.st.hatsudesk"
    compileSdk = 37
    // androidx.compose.ui 1.13.0 が API 37.1 以上を要求するため 37.2 を指す
    compileSdkMinor = 2

    // AGP 9.5 の既定 build-tools は 36.0.0。compileSdk 37 に合わせて 37.0.0 を固定する。
    // イメージ側（build/Containerfile）も 36.0.0 と 37.0.0 の両方を焼いているので、
    // ビルド時に SDK を取りに行かない。
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "net.st.hatsudesk"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"

        // 画面に出す版情報はここから作る。手書きの文字列が設定からずれないように。
        buildConfigField("String", "COMPILE_SDK", "\"$compileSdk.${compileSdkMinor ?: 0}\"")
        buildConfigField("String", "BUILD_TOOLS_PIN", "\"$buildToolsVersion\"")
        buildConfigField("String", "TARGET_SDK", "\"$targetSdk\"")
        // Tesseract の .so は既定で arm64-v8a だけを同梱する（ADR 0013 の実測で増分が最小）。
        // 実機（arm64）でしか動かさない前提で、APK を膨らませない。
        ndk {
            abiFilters += "arm64-v8a"
        }

        // 実機の計測用。UI を触らないテストだけを置く（ロック解除が要らない検証）。
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // 製品の ABI は arm64-v8a だけ。-Phatsu.abis を渡しても release には効かせない
            // （層3e の抜け道を debug に閉じる。ADR 0016）。
            ndk {
                abiFilters += "arm64-v8a"
            }
        }
        getByName("debug") {
            // 層3e（エミュレータ）は x86_64 を要る。検証のときだけ広げる。
            // 既定は arm64-v8a のままなので、通常の debug ビルドは変わらない。
            ndk {
                abiFilters += hatsuAbis
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.activity.compose)
    // 画面に戻ったとき（ON_RESUME）に保存枚数を数え直すため
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    // OCR は Tesseract4Android（標準版）＋ tessdata_fast の jpn（ADR 0013）。:core には入れない。
    implementation(libs.tesseract4android)
    // regions.json（filesDir、APK に焼き込まない領域定義）の読み書きに使う。
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit4)

    // 実機の計測は「UI を触らない」形に限る（端末のロック解除を要らない検証にする）。
    // Activity もタップも使わないので、画面が点いていなくても走る。
    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
}
