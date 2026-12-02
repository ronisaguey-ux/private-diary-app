plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.rsystems.privatediary"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.rsystems.privatediary"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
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
        resources.excludes += setOf("META-INF/*")
    }
}

dependencies {
    // argon2kt is the only dependency we want. Its transitive AndroidX/AppCompat
    // baggage is excluded so the APK carries no AppCompat and no AndroidX UI stack.
    implementation("com.lambdapioneer.argon2kt:argon2kt:1.6.0") {
        exclude(group = "androidx.appcompat")
        exclude(group = "androidx.fragment")
        exclude(group = "androidx.activity")
        exclude(group = "androidx.loader")
        exclude(group = "androidx.viewpager")
        exclude(group = "androidx.drawerlayout")
        exclude(group = "androidx.customview")
        exclude(group = "androidx.emoji2")
        exclude(group = "androidx.profileinstaller")
        exclude(group = "androidx.savedstate")
        exclude(group = "androidx.lifecycle")
        exclude(group = "androidx.core")
        exclude(group = "androidx.annotation")
    }
}
