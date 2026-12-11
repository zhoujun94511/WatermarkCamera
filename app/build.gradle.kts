import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.reader(Charsets.UTF_8).use { load(it) }
    }
}

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) {
        file.reader(Charsets.UTF_8).use { load(it) }
    }
}

fun signingValue(envKey: String, propKey: String): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

val releaseStorePath = signingValue("ANDROID_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingValue("ANDROID_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("ANDROID_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
).all { it != null }

/**
 * 构建期将本地密钥做 XOR + Base64 编码，避免明文硬编码进入源码与 BuildConfig。
 * 运行时由 KeyCipher 使用相同盐值解码。
 */
fun encodeSecret(plain: String, salt: String = "WorkStampCameraV1#2026"): String {
    if (plain.isBlank()) return ""
    val data = plain.toByteArray(Charsets.UTF_8)
    val key = salt.toByteArray(Charsets.UTF_8)
    val out = ByteArray(data.size) { i ->
        (data[i].toInt() xor key[i % key.size].toInt()).toByte()
    }
    return Base64.getEncoder().encodeToString(out)
}

val baiduAkPlain = (System.getenv("BAIDU_AK") ?: localProps.getProperty("BAIDU_AK", "")).trim()
val baiduAkEncoded = encodeSecret(baiduAkPlain)
val baiduQps = (System.getenv("BAIDU_QPS") ?: localProps.getProperty("BAIDU_QPS", "2")).trim().toIntOrNull()?.coerceAtLeast(1) ?: 2

android {
    namespace = "com.workstamp.camera"
    compileSdk = 35

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStorePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    defaultConfig {
        applicationId = "com.workstamp.camera"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 仅保留真机常用 ARM 架构原生库，剔除 x86/x86_64 模拟器库以瘦身 APK
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }

        buildConfigField("String", "BAIDU_AK_ENC", "\"$baiduAkEncoded\"")
        buildConfigField("int", "BAIDU_QPS", "$baiduQps")
    }

    androidResources {
        // 默认资源为英文，values-zh 为简体中文；新增语言需同步 res/xml/locales_config.xml 与 i18n 包
        localeFilters += listOf("en", "zh", "zh-rCN")
    }

    buildTypes {
        // 日志级别：LOG_LEVEL 控制 logcat 输出下限，LOG_FILE_LEVEL 控制写入日志文件的下限，
        // LOG_RUNTIME_SWITCH 决定是否允许 adb 广播运行时切换（见 AppLogger）
        debug {
            buildConfigField("String", "LOG_LEVEL", "\"DEBUG\"")
            buildConfigField("String", "LOG_FILE_LEVEL", "\"INFO\"")
            buildConfigField("boolean", "LOG_RUNTIME_SWITCH", "true")
            buildConfigField("boolean", "LOG_VERBOSE_COMPILED", "true")
            // 百度故障注入开关（见 BaiduFaultInjector），仅用于验证兜底定位
            buildConfigField("boolean", "BAIDU_FAULT_SWITCH", "true")
            // JVM 单测覆盖率：./gradlew createDebugUnitTestCoverageReport
            enableUnitTestCoverage = true
        }
        release {
            // 生产环境只输出 ERROR；v/d/i/w 调用另由 proguard-rules.pro 在编译期移除
            buildConfigField("String", "LOG_LEVEL", "\"ERROR\"")
            buildConfigField("String", "LOG_FILE_LEVEL", "\"ERROR\"")
            buildConfigField("boolean", "LOG_RUNTIME_SWITCH", "false")
            // 编译期常量：惰性 v/d 日志在 release 中成为死代码被 R8 整体移除
            buildConfigField("boolean", "LOG_VERBOSE_COMPILED", "false")
            buildConfigField("boolean", "BAIDU_FAULT_SWITCH", "false")
            // 暂时不把百度 AK 打进 release：逆地理与 IP 定位会跳过百度，走系统与公开兜底。恢复时删掉这一行。
            buildConfigField("String", "BAIDU_AK_ENC", "\"\"")
            isMinifyEnabled = true
            isShrinkResources = true
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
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
        viewBinding = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

// 固定 JVM 单元测试语言区域为简体中文，确保中文日期/星期/12小时制断言在任意宿主机一致
tasks.withType<Test>().configureEach {
    systemProperty("user.language", "zh")
    systemProperty("user.country", "CN")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)

    // CameraX 核心四件套
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // EXIF、DataStore 与协程
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.kotlinx.coroutines.android)

    // 水印样式 JSON 配置解析（仅用树形 API，不依赖反射）
    implementation(libs.gson)

    // 本地照片列表、开屏 Lottie 动效与 Google GMS 融合定位兼容（无 GMS 设备自动跳过回退原生）
    implementation(libs.androidx.recyclerview)
    implementation(libs.lottie)
    implementation(libs.play.services.location)

    testImplementation(libs.junit)
    // 真实 org.json 实现：android.jar 中的是空桩，单测需要解析地址服务的 JSON 响应
    testImplementation(libs.org.json)
    androidTestImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// 水印样式配置门禁：打包 assets 前只跑样式校验与隐私示例数据单测，非法样式 JSON 或真实住址让 debug / release 构建直接失败
afterEvaluate {
    val unitTest = tasks.named<Test>("testDebugUnitTest").get()
    val templateGate = tasks.register<Test>("validateWatermarkTemplates") {
        group = "verification"
        description = "校验 assets/watermark_templates 下的水印样式配置（规则见 docs/WATERMARK_TEMPLATES.md）并扫描源码与文档中的真实住址"
        testClassesDirs = unitTest.testClassesDirs
        classpath = unitTest.classpath
        workingDir = unitTest.workingDir
        inputs.dir("src/main/assets/watermark_templates")
        inputs.dir(rootProject.file("docs"))
        inputs.dir(rootProject.file("scripts"))
        inputs.file(rootProject.file("README.md"))
        inputs.file(rootProject.file("README_en.md"))
        inputs.file("build.gradle.kts")
        inputs.dir("src/main/res")
        filter {
            includeTestsMatching("com.workstamp.camera.PrivacyFixtureTest")
            includeTestsMatching("com.workstamp.camera.watermark.BundledTemplatesTest")
            includeTestsMatching("com.workstamp.camera.watermark.TemplateSpecLoaderTest")
            includeTestsMatching("com.workstamp.camera.watermark.TemplateRulesDocTest")
            includeTestsMatching("com.workstamp.camera.i18n.LocaleCatalogTest")
        }
    }
    tasks.matching { it.name == "mergeDebugAssets" || it.name == "mergeReleaseAssets" }.configureEach {
        dependsOn(templateGate)
    }
}

// release 产物用英文文件名，避免 Windows 工具无法打开中文路径。手机上的应用名仍是「水印相机」。
val releaseTimestamp: String = SimpleDateFormat("yyyyMMdd_HHmm").format(Date())
android.applicationVariants.all {
    if (buildType.name == "release") {
        val variantVersion = versionName
        outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName =
                "WatermarkCamera_v${variantVersion}_$releaseTimestamp.apk"
        }
    }
}

// 未签名的 release 包无法安装也无法覆盖升级，缺少签名配置时直接失败而不是静默产出
tasks.configureEach {
    if (!hasReleaseSigning && (name == "packageRelease" || name == "signReleaseBundle")) {
        doFirst {
            throw GradleException(
                "缺少 release 签名配置：请设置 ANDROID_KEYSTORE_PATH / ANDROID_KEYSTORE_PASSWORD / " +
                    "ANDROID_KEY_ALIAS / ANDROID_KEY_PASSWORD 环境变量，或参照 keystore.properties.template 创建 keystore.properties",
            )
        }
    }
}
