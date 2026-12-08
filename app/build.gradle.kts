plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.catminiprint"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.catminiprint"
        minSdk = 26
        targetSdk = 34
        versionCode = 13
        versionName = "2.10"
    }

    // As fontes em assets/ precisam ficar sem compressão no APK, senão o
    // Typeface.Builder não consegue abri-las (o workflow baixa os .ttf).
    androidResources {
        noCompress += "ttf"
    }

    signingConfigs {
        getByName("debug") {
            // Chave fixa de depuração: todo build usa a mesma chave, então
            // o APK novo instala por cima do anterior sem desinstalar.
            // O arquivo vem de app/debug.keystore.b64, decodificado pelo
            // workflow antes do build (a API do GitHub não aceita binário).
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.2")
    implementation("com.google.zxing:core:3.5.3")
}
