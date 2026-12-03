plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

fun oauthSetting(name: String) =
    providers.gradleProperty(name).orElse(providers.environmentVariable(name)).getOrElse("").trim()

fun buildConfigString(value: String) = "\"" + value.replace("\\", "\\\\")
    .replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r") + "\""

val wpComClientId = oauthSetting("WPCOM_CLIENT_ID")
val wpComClientSecret = oauthSetting("WPCOM_CLIENT_SECRET")
val wpComCallbackHost = oauthSetting("WPCOM_CALLBACK_HOST")
    .takeIf { it.matches(Regex("([a-z0-9-]+\\.)+[a-z0-9-]+")) }.orEmpty()
val wpComConfigured = listOf(wpComClientId, wpComClientSecret, wpComCallbackHost).all { it.isNotEmpty() }

android {
    namespace = "org.wordpress.android.port"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.wordpress.android.port"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "WPCOM_CLIENT_ID", buildConfigString(if (wpComConfigured) wpComClientId else ""))
        buildConfigField("String", "WPCOM_CLIENT_SECRET", buildConfigString(if (wpComConfigured) wpComClientSecret else ""))
        buildConfigField("String", "WPCOM_REDIRECT_URI", buildConfigString(
            if (wpComConfigured) "https://$wpComCallbackHost/oauth2-callback" else "",
        ))
        manifestPlaceholders["wpComCallbackHost"] = if (wpComConfigured) wpComCallbackHost else "wordpress.invalid"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.05.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("org.jsoup:jsoup:1.18.3")
    testImplementation("junit:junit:4.13.2")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.json:json:20240303")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.05.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
