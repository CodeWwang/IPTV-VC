plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val iptvVersion = "2.1"

android {
    namespace = "com.fnos.iptv.tv"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.iptv.live.iptv20"
        minSdk = 23
        targetSdk = 35
        versionCode = 25
        versionName = iptvVersion
        resValue("string", "app_name", "维奇智能 VCTV")
        resValue("string", "subscription_loading", "维奇智能 VCTV · 正在获取订阅")
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
}

// Single delivery location for every future VCTV version.
tasks.register<Copy>("deliverRelease") {
    group = "distribution"
    description = "Build release and copy it to dist/VCTV<version>.apk"
    dependsOn("assembleRelease")
    from(layout.buildDirectory.file("outputs/apk/release/app-release.apk"))
    into(rootProject.layout.projectDirectory.dir("dist"))
    rename { "VCTV$iptvVersion.apk" }
}
