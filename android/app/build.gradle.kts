import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
}

android {
    namespace = "cmoda7.ispcam"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "cmoda7.ispcam"
        minSdk = 29              // MediaStore without storage permission, UsbRequest with timeouts
        targetSdk = 35
        versionCode = 2
        versionName = "0.2"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The APK is a debug build signed with the build machine's throw-away key.
    // There is deliberately no release signing configuration.
    testOptions.unitTests.all {
        it.testLogging { events("passed", "failed", "skipped") }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
