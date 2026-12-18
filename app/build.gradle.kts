plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystorePath = System.getenv("ANDROID_KEYSTORE_FILE")
val keystorePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
val keyAliasValue = System.getenv("ANDROID_KEY_ALIAS")
val keyPasswordValue = System.getenv("ANDROID_KEY_PASSWORD")
val hasReleaseSigning = listOf(
    keystorePath,
    keystorePassword,
    keyAliasValue,
    keyPasswordValue
).all { !it.isNullOrBlank() }

android {
    namespace = "com.fflivemic.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.fflivemic.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 9
        versionName = "0.9.0-youtube-rtmp"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("stable") {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword!!
                keyAlias = keyAliasValue!!
                keyPassword = keyPasswordValue!!
            }
        }
    }

    buildTypes {
        // Debug builds use Android's standard debug key and do not require
        // private GitHub Secrets or a user-provided keystore.
        getByName("debug") {
            isDebuggable = true
        }

        getByName("release") {
            isMinifyEnabled = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("stable")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.github.pedroSG94.RootEncoder:library:2.8.1")
    implementation("com.google.android.gms:play-services-auth:21.3.0")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}
