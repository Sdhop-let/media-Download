import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    id("com.chaquo.python")
}

val releaseSigningPropertiesPath = System.getenv("ANDROID_KEYSTORE_PROPERTIES")?.takeIf { it.isNotBlank() }
    ?.let(::File)
val releaseSigningProperties = Properties().apply {
    releaseSigningPropertiesPath?.let { propertiesFile ->
        require(propertiesFile.isFile) { "ANDROID_KEYSTORE_PROPERTIES does not exist: ${propertiesFile.absolutePath}" }
        propertiesFile.inputStream().use(::load)
    }
}
fun signingValue(environmentName: String, propertyName: String): String? =
    System.getenv(environmentName)?.takeIf { it.isNotBlank() }
        ?: releaseSigningProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }
val configuredKeystorePath = signingValue("ANDROID_KEYSTORE_PATH", "storeFile")
val releaseKeystoreFile = configuredKeystorePath?.let { path ->
    val file = File(path)
    if (file.isAbsolute) file else File(releaseSigningPropertiesPath?.parentFile ?: rootProject.projectDir, path)
}
val releaseStorePassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("ANDROID_KEY_PASSWORD", "keyPassword")

// T8.8：本机 Windows 构建目录迁到 D 盘——pip 解压数千小文件可能触发安全软件反勒索检测。
// CI / 其他开发机通过 EP_BUILD_DIR 覆盖；Linux 默认放项目目录的 build-epdownloader/app。
val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val windowsBuildDir = File("D:/AndroidDev/build-epdownloader/app")
val defaultBuildDir = if (isWindows && windowsBuildDir.parentFile.exists()) windowsBuildDir.path
    else "${rootProject.projectDir}/build-epdownloader/app"
layout.buildDirectory.set(File(System.getenv("EP_BUILD_DIR")?.takeIf { it.isNotBlank() } ?: defaultBuildDir))

android {
    namespace = "com.ep.donwnloader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.ed.alldownload"
        minSdk = 33
        targetSdk = 35
        versionCode = 5
        versionName = "1.3.1"
        ndk {
            // Python 解释器是原生组件：真机 arm64 + 模拟器 x86_64（无需安装 NDK）
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            // Prefer CI environment secrets; local release builds may read an external, untracked properties file.
            storeFile = releaseKeystoreFile
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseKeyPassword
        }
    }

    buildTypes {
        debug {
            // Keep local preview builds installable alongside the production application ID.
            applicationIdSuffix = ".preview"
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Kotlin 2.4：kotlinOptions DSL 已移除，统一 compilerOptions
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources.excludes += "META-INF/*"
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        // 构建机 Python：Chaquopy 需支持的 3.12；CI 通过 CHAQUOPY_BUILD_PYTHON 显式传 setup-python 路径。
        // 本机 Windows 默认专用 Python 3.12，其他系统默认 python3。
        val localPython312 = File("D:/Python312/python.exe")
        buildPython = listOf(System.getenv("CHAQUOPY_BUILD_PYTHON")?.takeIf { it.isNotBlank() }
            ?: if (isWindows && localPython312.isFile) localPython312.path else if (isWindows) "python" else "python3")
        // T8.8 注：不使用 pip {} 配置——构建期 pip 解压数千文件会触发联想安全软件
        // 反勒索启发式把 pip 子进程挂死。yt-dlp 2026.8.19 + PySocks 1.7.1（纯 Python）
        // 已直接放进 src/main/python/，Chaquopy 作为 app Python 源码打包，无需 pip。
    }
}

val requireReleaseSigning = tasks.register("requireReleaseSigning") {
    group = "verification"
    description = "Fail release builds unless a stable release keystore is configured."
    doLast {
        val missing = buildList {
            if (releaseKeystoreFile == null) add("storeFile / ANDROID_KEYSTORE_PATH")
            if (releaseStorePassword == null) add("storePassword / ANDROID_KEYSTORE_PASSWORD")
            if (releaseKeyAlias == null) add("keyAlias / ANDROID_KEY_ALIAS")
            if (releaseKeyPassword == null) add("keyPassword / ANDROID_KEY_PASSWORD")
        }
        check(missing.isEmpty()) {
            "Release signing is not configured. Set these entries in keystore.properties or CI environment: ${missing.joinToString()}."
        }
        check(releaseKeystoreFile!!.isFile) { "Release keystore does not exist: ${releaseKeystoreFile.absolutePath}" }
    }
}

tasks.configureEach {
    if (name == "preReleaseBuild") dependsOn(requireReleaseSigning)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.security:security-crypto:1.1.0")   // Legacy encrypted-preferences migration and Keystore-backed credential storage
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    testImplementation("junit:junit:4.13.2")

}
