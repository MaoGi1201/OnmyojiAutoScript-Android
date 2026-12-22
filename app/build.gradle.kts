import java.util.Properties

plugins { id("com.android.application"); id("com.chaquo.python"); id("org.jetbrains.kotlin.plugin.compose") }
android {
    namespace = "com.oas.android"
    compileSdk { version = release(37) }
    buildToolsVersion = "36.0.0"
    // SPAKE2 pairing bridge (adb_pairing.cpp) links BoringSSL via prefab.
    buildFeatures { prefab = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    defaultConfig {
        applicationId = "com.oas.android"
        minSdk = 28
        targetSdk = 35
        // 上游 1.0.3 + 本仓日服改造（OASX 0.3.25 界面 / RapidOCR / 百鬼夜行 / 应用内更新）合成 1.0.5-jp。
        versionCode = 32
        versionName = "1.0.20-jp"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        // OpenCV's prefab ships a shared-STL build, so the pairing library must match it.
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
            }
        }
        // Release repo baked into the built-in updater. CI passes -PreleaseRepo=<owner>/<repo>
        // so a fork publishes and checks its own Releases without touching code.
        // 双通道：GitHub 为主，Gitee 为备（主源连不上/没有 Release 时自动回退）。
        // releaseHost=gitee 时用 Gitee 的 latest-release API 解析 tag（Gitee 没有 GitHub 的
        // releases/latest/download 别名）。
        val releaseRepo = providers.gradleProperty("releaseRepo").getOrElse(
            providers.environmentVariable("OASA_RELEASE_REPO")
                .getOrElse("MaoGi1201/OnmyojiAutoScript-Android")
        )
        val releaseHost = providers.gradleProperty("releaseHost").getOrElse(
            providers.environmentVariable("OASA_RELEASE_HOST").getOrElse("github")
        )
        val fallbackRepo = providers.gradleProperty("fallbackRepo").getOrElse(
            providers.environmentVariable("OASA_FALLBACK_REPO")
                .getOrElse("onikiri/OnmyojiAutoScript-Android")
        )
        val fallbackHost = providers.gradleProperty("fallbackHost").getOrElse(
            providers.environmentVariable("OASA_FALLBACK_HOST").getOrElse("gitee")
        )
        buildConfigField("String", "RELEASE_REPO", "\"$releaseRepo\"")
        buildConfigField("String", "RELEASE_HOST", "\"$releaseHost\"")
        buildConfigField("String", "FALLBACK_REPO", "\"$fallbackRepo\"")
        buildConfigField("String", "FALLBACK_HOST", "\"$fallbackHost\"")
    }
    signingConfigs {
        val propsFile = rootProject.file("keystore/keystore.properties")
        if (propsFile.isFile) {
            val props = Properties().apply { propsFile.inputStream().use { load(it) } }
            create("release") {
                storeFile = rootProject.file("keystore/" + props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    buildFeatures { aidl = true; buildConfig = true; compose = true }
    // Keep the bundled ONNX models stored (not deflated) so PythonOnnxSession.openAsset can
    // mmap them straight out of the APK instead of paying a 45 MB extraction on first run.
    androidResources { noCompress += "onnx" }
    // liboas_launcher.so is exec'd by adb shell (uid 2000) from nativeLibraryDir, which only
    // works when the .so actually exists on disk. With the modern default (extractNativeLibs
    // = false) the library lives inside the APK and execve has nothing to run.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
chaquopy {
    defaultConfig {
        version = "3.10"
        // Desktop CPython used only to build wheels; override with -PpythonExecutable=... or OASA_PYTHON.
        buildPython(
            providers.gradleProperty("pythonExecutable").getOrElse(
                providers.environmentVariable("OASA_PYTHON").getOrElse("D:/PythonProgram/OnmyojiAutoScript/toolkit/python.exe")
            )
        )
        pip {
            install("numpy==1.23.3")
            install("pandas==1.5.0")
            install("opencv-python==4.5.1.48")
            install("Pillow")
            install("rich==13.3.5")
            install("pyyaml==6.0.3")
            install("requests==2.32.3")
            install("cached-property==1.5.2")
            install("inflection==0.5.1")
            install("anytree==2.8.0")
            install("cn2an==0.5.23")
            install("typing-extensions==4.12.2")
            install("filelock==3.16.1")
            install("tqdm==4.65.0")
            install("retry==0.9.2")
            install("pydantic==2.10.0")
            install("scipy")
            install("psutil")
            install("lxml")
            install("cryptography")
            install("pycryptodome")
            install("dnspython")
            install("PySocks")
            install("future==1.0.0")
            install("fastapi==0.104.1")
            install("websockets==13.1")
            install("shapely")
            options("--find-links", "${rootProject.projectDir}/.toolchains/wheels")
        }
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    // FileProvider 与 APK 安装用的 ContextCompat；activity-compose 只带了传递依赖，显式声明更稳。
    implementation("androidx.core:core-ktx:1.15.0")
    // APK 体积约 350MB，单连接极易中断；用 OkHttp 做四连接 Range 分段下载。
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // BoringSSL prefab package: supplies SPAKE2 / HKDF / AES-GCM to the pairing bridge.
    implementation("io.github.vvb2060.ndk:boringssl:20251124")
    // Self-signed certificate for adbd pairing TLS (CN=00), same approach as Shizuku.
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    // Exempts Conscrypt from the hidden-API blocklist so TLS exporter material can be read.
    implementation("org.lsposed.hiddenapibypass:hiddenapibypass:6.1")
    implementation("org.opencv:opencv:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.20.0")
    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (the mockable android.jar only has stubs).
    testImplementation("org.json:json:20160810")
}
