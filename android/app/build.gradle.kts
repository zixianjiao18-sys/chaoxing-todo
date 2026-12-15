plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.chaoxing.todo"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.chaoxing.todo"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        // 编译那一刻的时间戳：用来和 GitHub release 的 updated_at 比，判断有没有新版
        buildConfigField("long", "BUILD_TIME", "${System.currentTimeMillis()}L")
    }

    // 固定签名：GitHub Actions 每次都是全新环境，默认的 debug.keystore
    // 每次重新生成 → 指纹不同 → 覆盖安装报「签名冲突」。
    // 这里用仓库里一份固定的 keystore，保证每版指纹一致。
    signingConfigs {
        create("fixed") {
            storeFile = file("../keystore/release.jks")
            storePassword = "chaoxing2026"
            keyAlias = "chaoxing"
            keyPassword = "chaoxing2026"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            signingConfig = signingConfigs.getByName("fixed")
            // R8 裁剪 + 资源压缩：debug 包 8.4MB → release 约 3MB，下载快一倍多
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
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

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    // 扫二维码 / 从截图识别二维码
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
}
