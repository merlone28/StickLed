plugins {
    id("com.android.application")
}

android {
    namespace = "com.mirko.stickled"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.mirko.stickled"
        minSdk = 29
        targetSdk = 34
        versionCode = 2
        versionName = "1.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
