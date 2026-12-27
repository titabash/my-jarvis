import java.util.Properties

plugins { id("com.android.application") }

// Your own names for the app and the agent: appName=... and agentName=... in local.properties.
val own = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.reader()?.use { load(it) } }
fun name(key: String, usual: String) = own.getProperty(key) ?: usual

android {
    namespace = "dev.aurapilot"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.aurapilot"
        minSdk = 34 // takeScreenshotOfWindow / getBoundsInWindow
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0"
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
    implementation("androidx.xr.arcore:arcore:1.0.0") // the only official way to see the hands
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517") // android.jar only has stubs of org.json
}
