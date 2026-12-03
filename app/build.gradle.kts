plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.vidsstudio.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vidsstudio.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 13
        versionName = "2.2"
    }

    buildFeatures {
        buildConfig = true
    }

    // نسختان:
    //  lite  = بدون خدمة إمكانية الوصول → يُثبَّت دون حظر Play Protect (نسخ + التالي)
    //  auto  = مع الإنشاء التلقائي (قد يحظرها Play Protect عند التثبيت من خارج المتجر)
    flavorDimensions += "mode"
    productFlavors {
        create("lite") {
            dimension = "mode"
            buildConfigField("boolean", "AUTO", "false")
        }
        create("auto") {
            dimension = "mode"
            versionNameSuffix = "-auto"
            buildConfigField("boolean", "AUTO", "true")
        }
    }

    buildTypes {
        release {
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

    lint {
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.browser:browser:1.8.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // دمج الفيديوهات على الجهاز
    implementation("androidx.media3:media3-transformer:1.5.0")
    implementation("androidx.media3:media3-effect:1.5.0")
    implementation("androidx.media3:media3-common:1.5.0")
}
