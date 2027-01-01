import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keys = Properties().apply {
    val f = rootDir.resolve("../.tools/keys/keystore.properties")
    if (f.exists()) f.inputStream().use(::load)
}

android {
    namespace = "com.aicoc.app"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    defaultConfig {
        applicationId = "com.aicoc.table"
        minSdk = 26
        targetSdk = 36
        versionCode = 10001
        versionName = "1.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 仅保留主流 64 位 ARM 架构以精简包体
            abiFilters += "arm64-v8a"
        }
    }
    signingConfigs {
        if (keys.isNotEmpty()) create("release") {
            storeFile = file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 无正式签名配置时回退 debug 签名，保证 CI 产物可直接安装
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    sourceSets["test"].kotlin.directories.add("../core/src/mock/kotlin")
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            // 安卓运行库由 scripts/robolectric.sh 下载到 .tools，不使用用户目录里的 .m2
            it.systemProperty("robolectric.offline", "true")
            it.systemProperty("robolectric.dependency.dir", rootDir.resolve("../.tools/robolectric").normalize().path)
            it.systemProperty("robolectric.graphicsMode", "NATIVE")
            it.systemProperty("shots", rootDir.resolve("../test-results/android").normalize().path)
            it.systemProperty("java.io.tmpdir", rootDir.resolve("../.tools/tmp").normalize().path)
            it.systemProperty("user.home", rootDir.resolve("../.tools/tmp/home").normalize().path)
            it.jvmArgs("--add-opens=java.base/java.lang=ALL-UNNAMED", "--add-opens=java.base/java.nio=ALL-UNNAMED", "--add-opens=java.base/java.util=ALL-UNNAMED")
            it.maxHeapSize = "2g"
            it.testLogging {
                events("failed")
                showStandardStreams = true
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
        }
    }
    androidResources {
        // 保留全部中英文 CMap 与字体，仅排除日文/韩文 CMap（省约 469 KiB），使单包可落入 5 MiB 以内
        ignoreAssetsPattern = listOf(
            "!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*",
            "!CVS", "!thumbs.db", "!picasa.ini", "!*~",
            "!Adobe-Japan*", "!Adobe-Korea*", "!UniJIS-*", "!UniKS-*",
            "!KSC*", "!83pv-*", "!90ms-*", "!90pv-*", "!Add-*", "!Ext-*",
        ).joinToString(":")
    }
    packaging {
        jniLibs {
            // 压缩 libsqliteJni.so 等原生库以减小 APK 体积
            useLegacyPackaging = true
        }
        resources.excludes += setOf(
            "META-INF/*.version",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "DebugProbesKt.bin",
            // pdfbox-android 传递引入的后量子加密/x509 查表，提取文字不需要
            "org/bouncycastle/pqc/**",
            "org/bouncycastle/x509/**",
        )
    }
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.foundation.layout.ExperimentalLayoutApi",
        )
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.sqlite:sqlite-bundled:2.7.1")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")

    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("com.squareup.okhttp3:mockwebserver3:5.5.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
}
