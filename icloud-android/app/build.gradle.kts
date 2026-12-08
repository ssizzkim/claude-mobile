plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ssizz.iclouddrive"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ssizz.iclouddrive"
        minSdk = 29
        targetSdk = 34
        versionCode = 3
        versionName = "1.2"
    }

    // 개인 사이드로드용 고정 서명 키. 빌드마다 같은 키로 서명해야
    // 새 버전을 기존 앱 위에 덮어 설치(업데이트)할 수 있다.
    // (공개 저장소에 있으므로 Play 스토어 배포용 키로는 쓰지 말 것)
    signingConfigs {
        create("sideload") {
            storeFile = file("sideload.jks")
            storePassword = "wZQEfp_cNbqyR0TETY8M0sxVTzzxrc26"
            keyAlias = "icloudfiles"
            keyPassword = "wZQEfp_cNbqyR0TETY8M0sxVTzzxrc26"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("sideload")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.android.material:material:1.12.0")
}
