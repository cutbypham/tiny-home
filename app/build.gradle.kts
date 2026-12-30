plugins {
    id("com.android.application")
}

android {
    namespace = "com.cutbypham.tinyhome"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.cutbypham.tinyhome"
        minSdk = 26
        targetSdk = 35
        versionCode = 32
        versionName = "0.5.10"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            vcsInfo {
                include = false
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            excludes += listOf(
                "META-INF/**",
                "kotlin/**",
                "**/*.kotlin_builtins",
                "**/*.json",
                "**/*.properties",
                "**/*.textproto"
            )
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // Pure Java, zero Kotlin, zero external dependencies.
}
