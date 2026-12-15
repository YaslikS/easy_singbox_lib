plugins {
    alias(libs.plugins.androidLibrary)
}

android {
    namespace = "com.yasliks.singbox"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    compileOnly(files("libs/libbox.aar"))
}
