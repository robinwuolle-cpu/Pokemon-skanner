plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "se.robin.pokemonskanner"
    compileSdk = 35

    defaultConfig {
        applicationId = "se.robin.pokemonskanner"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "0.3.1"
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
