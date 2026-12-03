import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.trident.app"
    compileSdk = 34

    // 每次编译自动生成新版本号：versionCode 取"距 2024-01-01 的秒数"，单调递增且每秒唯一；
    // versionName 带日期时刻，构建时间写进 BuildConfig，应用内"版本"卡直接可读。
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    val buildTime = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    val buildCode = ((System.currentTimeMillis() - 1_704_067_200_000L) / 1000L).toInt()

    defaultConfig {
        applicationId = "dev.trident.app"
        // 支持范围锁定 Google Pixel 3 及以上（最低 Android 9 / API 28），
        // 这条线以上的机型全部通过 ARCore 认证并带气压计，不必在真机上做能力降级。
        minSdk = 28
        targetSdk = 34
        versionCode = buildCode
        versionName = "1.6.0#$stamp"
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
        buildConfigField("String", "BUILD_STAMP", "\"$stamp\"")
    }

    // release 签名：密钥库文件与口令放在 keystore/keystore.properties，
    // 字段缺失时自动跳过（保证别人 clone 下来仍能编 debug）
    val ksProps = Properties().apply {
        val f = rootProject.file("keystore/keystore.properties")
        if (f.exists()) f.inputStream().use { load(it) }
    }

    signingConfigs {
        if (ksProps.getProperty("storeFile") != null) {
            create("release") {
                storeFile = rootProject.file(ksProps.getProperty("storeFile"))
                storePassword = ksProps.getProperty("storePassword")
                keyAlias = ksProps.getProperty("keyAlias")
                keyPassword = ksProps.getProperty("keyPassword")
                // minSdk 28 不需要 v1（JAR）签名；v3 用于密钥轮换，生产包建议开
                enableV1Signing = false
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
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
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    // ARCore: 6DoF pose only, no rendering
    implementation(libs.google.arcore)
}

