plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Version comes from the git tag in CI (-PjayVersion=0.1.0); local builds are 0.0.0.
val jayVersion: String = (findProperty("jayVersion") as String?)?.removePrefix("v") ?: "0.0.0"
val jayCode: Int = jayVersion.split(".").map { it.toIntOrNull() ?: 0 }.let { p ->
    (p.getOrElse(0) { 0 } * 10000) + (p.getOrElse(1) { 0 } * 100) + p.getOrElse(2) { 0 }
}.coerceAtLeast(1)

android {
    namespace = "com.sugaredhat.jay"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.sugaredhat.jay"
        minSdk = 26
        targetSdk = 35
        versionCode = jayCode
        versionName = jayVersion
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("JAY_KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("JAY_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("JAY_KEY_ALIAS") ?: "jay"
                keyPassword = System.getenv("JAY_KEYSTORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val rel = signingConfigs.getByName("release")
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += setOf("OldTargetApi", "GradleDependency", "NewerVersionAvailable")
    }
}

dependencies {
    implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
