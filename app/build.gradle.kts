plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.novika.assistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.novika.assistant"
        minSdk = 26
        targetSdk = 35
        val buildNum = (project.findProperty("buildNum") as String?)?.toIntOrNull() ?: 1
        versionCode = buildNum
        versionName = "build-$buildNum"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
