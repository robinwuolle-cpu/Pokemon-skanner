plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Byggnumret från GitHub Actions blir en del av versionen, så att man ser vilken APK som är installerad.
val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "se.robin.pokemonskanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "se.robin.pokemonskanner"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.4 (build $buildNumber)"
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/*.version",
                "META-INF/versions/**",
                "META-INF/native-image/**",
                "**/module-info.class",
                "/META-INF/{AL2.0,LGPL2.1}",
            )
        }
    }
}

dependencies {
    // Gratis textigenkänning i telefonen (ingen nyckel, fungerar offline).
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
