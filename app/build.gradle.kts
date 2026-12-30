import java.util.Properties

plugins { id("com.android.application") }

// Your own names for the app and the agent: appName=... and agentName=... in local.properties.
val own = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) } }
fun name(key: String, usual: String) = own.getProperty(key) ?: usual

android {
    namespace = "dev.aurapilot"
    compileSdk = 36
    androidResources {
        noCompress += "task" // the model is read in place
        generateLocaleConfig = true // so that the user can choose the app's language in the system's settings
    }
    lint { error += listOf("MissingTranslation", "ExtraTranslation", "HardcodedText") }
    defaultConfig {
        applicationId = "dev.aurapilot"
        minSdk = 34 // takeScreenshotOfWindow / getBoundsInWindow
        targetSdk = 36
        versionCode = 6
        versionName = "0.6.0"
        ndk { abiFilters += "arm64-v8a" } // the glasses; the recognition library is large
        resValue("string", "app_name", name("appName", "MyJARVIS"))
        buildConfigField("String", "AGENT_NAME", "\"${name("agentName", "JARVIS")}\"")
    }
    buildFeatures { buildConfig = true; resValues = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:5.4.0") // Android has no WebSocket client of its own
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
    implementation("androidx.xr.scenecore:scenecore:1.0.1") // the official way to fix something in the room
    implementation("androidx.xr.arcore:arcore:1.0.0") // the only official way to see the hands
    // Finds everyday things in the camera's picture, on the glasses. Its usage reports are cut off in the manifest.
    implementation("com.google.mediapipe:tasks-vision:1.5.0") {
        exclude(group = "com.google.ai.edge.litertlm")
        exclude(group = "com.google.ai.edge.litert", module = "litert-gpu")
        exclude(group = "androidx.work") // for fetching models later; ours is in the app
        exclude(group = "com.google.android.play")
    }
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // android.jar only has stubs of org.json
}
