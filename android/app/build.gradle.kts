plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "tr.com.novaindirici.mesaj"
    compileSdk = 36

    defaultConfig {
        applicationId = "tr.com.novaindirici.mesaj"
        minSdk = 24
        targetSdk = 36
        versionCode = 6
        versionName = "3.2.0"
        // Sunucu adresi: alan adı değişirse sadece burayı güncelleyin
        buildConfigField("String", "APP_URL", "\"https://voxiva.com.tr/\"")
    }

    // İmzalama: ortam değişkenleri verilirse release APK imzalanır (GitHub Actions gizli değerleri)
    val ksFile = System.getenv("NM_KEYSTORE_FILE")
    signingConfigs {
        if (ksFile != null && file(ksFile).exists()) {
            create("release") {
                storeFile = file(ksFile)
                storePassword = System.getenv("NM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("NM_KEY_ALIAS")
                keyPassword = System.getenv("NM_KEY_PASSWORD")
            }
        }
    }

    // İki dağıtım: "site" = voxiva.com.tr/indir APK'sı (kendini günceller), "play" = Google Play (Play günceller)
    flavorDimensions += "store"
    productFlavors {
        create("site") {
            dimension = "store"
            buildConfigField("String", "STORE", "\"site\"")
        }
        create("play") {
            dimension = "store"
            applicationId = "tr.com.voxiva.app"
            buildConfigField("String", "STORE", "\"play\"")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // İmza anahtarı verilmezse imzasız üretilir (sonra apksigner ile imzalanır)
            signingConfig = signingConfigs.findByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.core:core-splashscreen:1.0.1")
}
