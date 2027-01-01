import java.io.FileInputStream
import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Local-only AI defaults (local.properties is gitignored, never committed).
// Keys: mangalume.ai.base, mangalume.ai.key, mangalume.ai.model, mangalume.ai.reasoning.
val localProperties = Properties().also { props ->
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        FileInputStream(file).use { stream -> props.load(stream) }
    }
}

fun localAiValue(key: String, fallback: String): String {
    val value = localProperties.getProperty(key)?.trim().orEmpty()
    return value.ifEmpty { fallback }
}

fun gradleString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val aiApiBase = localAiValue("mangalume.ai.base", "https://api.airaw.top/v1")
val aiApiKey = localAiValue("mangalume.ai.key", "")
val aiModel = localAiValue("mangalume.ai.model", "deepseek-v4.1-flash")
val aiReasoning = localAiValue("mangalume.ai.reasoning", "high")

android {
    namespace = "com.mangalume.reader"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mangalume.reader"
        minSdk = 34
        targetSdk = 36
        versionCode = 12
        versionName = "0.9.1"

        buildConfigField("String", "AI_API_BASE", gradleString(aiApiBase))
        buildConfigField("String", "AI_API_KEY", gradleString(aiApiKey))
        buildConfigField("String", "AI_MODEL", gradleString(aiModel))
        buildConfigField("String", "AI_REASONING", gradleString(aiReasoning))

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            // Personal build: signed with the local debug keystore so it can be installed directly.
            signingConfig = signingConfigs.getByName("debug")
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

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/INDEX.LIST",
                "/META-INF/io.netty.versions.properties",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":parsers-bridge"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
}
