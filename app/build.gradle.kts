import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Product IDs are intentionally unset by default. No secrets or purchase tokens in BuildConfig.
val fpBillingProductId = providers.gradleProperty("fpBillingProductId").orElse("").get()
val fpBillingBasePlanId = providers.gradleProperty("fpBillingBasePlanId").orElse("").get()
require((fpBillingProductId.isEmpty() && fpBillingBasePlanId.isEmpty()) ||
    (fpBillingProductId.matches(Regex("[a-z0-9._]{1,100}")) && fpBillingBasePlanId.matches(Regex("[a-z0-9-]{1,63}")))) {
    "Both reviewed billing product and base plan identifiers are required"
}

// Production client configuration is intentionally empty in ordinary CI builds.
val fpRuntimeEnabled = providers.gradleProperty("fpRuntimeEnabled").orElse("false").get()
require(fpRuntimeEnabled in setOf("true", "false"))
// Candidate compiled for verification, never enabled by ordinary CI or release builds.
val fpPlayBillingEnabled = providers.gradleProperty("fpPlayBillingEnabled").orElse("false").get()
require(fpPlayBillingEnabled in setOf("true", "false"))
if (fpPlayBillingEnabled == "true") {
    require(fpRuntimeEnabled == "true" && fpBillingProductId.isNotBlank() && fpBillingBasePlanId.isNotBlank()) {
        "Reviewed runtime and Play configuration required"
    }
}
val runtimeKeys = mapOf(
    "FP_FIREBASE_PROJECT_ID" to "fpFirebaseProjectId",
    "FP_FIREBASE_APPLICATION_ID" to "fpFirebaseApplicationId",
    "FP_FIREBASE_CLIENT_KEY" to "fpFirebaseClientKey",
    "FP_API_ORIGIN" to "fpRuntimeApiOrigin",
    "FP_TERMS_URL" to "fpTermsUrl",
    "FP_PRIVACY_URL" to "fpPrivacyUrl",
    "FP_POLICY_VERSION" to "fpReviewedPolicyVersion"
)
val runtimeValues = runtimeKeys.mapValues { (_, key) ->
    if (fpRuntimeEnabled == "true") providers.gradleProperty(key).orElse("").get() else ""
}
fun reviewedHttps(value: String, origin: Boolean): Boolean = runCatching {
    val uri = URI(value)
    uri.scheme == "https" && uri.host?.matches(Regex("[a-zA-Z0-9-]+(?:[.][a-zA-Z0-9-]+)+")) == true &&
        uri.host.any { it.isLetter() } && !uri.host.endsWith(".invalid") && uri.userInfo == null &&
        uri.port in setOf(-1, 443) && uri.rawQuery == null && uri.rawFragment == null &&
        (if (origin) uri.path in setOf("", "/") else !uri.path.isNullOrBlank() && uri.path != "/") &&
        value.length <= 2048 && value.none { it.isISOControl() || it == '"' || it == '\\' }
}.getOrDefault(false)
if (fpRuntimeEnabled == "true") {
    require(runtimeValues.getValue("FP_FIREBASE_PROJECT_ID").matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")) &&
        !runtimeValues.getValue("FP_FIREBASE_PROJECT_ID").startsWith("demo-"))
    require(runtimeValues.getValue("FP_FIREBASE_APPLICATION_ID").matches(Regex("1:[0-9]{6,20}:android:[a-f0-9]{8,64}")))
    require(runtimeValues.getValue("FP_FIREBASE_CLIENT_KEY").matches(Regex("AIza[0-9A-Za-z_-]{35}")))
    require(reviewedHttps(runtimeValues.getValue("FP_API_ORIGIN"), true))
    require(reviewedHttps(runtimeValues.getValue("FP_TERMS_URL"), false) && reviewedHttps(runtimeValues.getValue("FP_PRIVACY_URL"), false))
    require(runtimeValues.getValue("FP_POLICY_VERSION") == "v1") { "Reviewed policy links and version required" }
}

android {
    namespace = "com.haebi.fitpartner"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.haebi.fitpartner"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // Canonical exercise data: preserve FP-06C asset path.
    sourceSets.getByName("main").assets.srcDir(rootProject.file("catalog/assets"))
    buildFeatures { compose = true; buildConfig = true }
    if (providers.gradleProperty("fpAuthEmulatorTest").orNull == "true") {
        sourceSets.getByName("androidTest").java.srcDir("src/authEmulatorTest/java")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            buildConfigField("String", "FP_BILLING_PRODUCT_ID", "\"$fpBillingProductId\"")
            buildConfigField("String", "FP_BILLING_BASE_PLAN_ID", "\"$fpBillingBasePlanId\"")
        }
        release {
            isMinifyEnabled = false
            buildConfigField("boolean", "FP_RUNTIME_ENABLED", fpRuntimeEnabled)
            buildConfigField("boolean", "FP_PLAY_BILLING_ENABLED", fpPlayBillingEnabled)
            buildConfigField("String", "FP_BILLING_PRODUCT_ID", "\"$fpBillingProductId\"")
            buildConfigField("String", "FP_BILLING_BASE_PLAN_ID", "\"$fpBillingBasePlanId\"")
            runtimeValues.forEach { (name, value) -> buildConfigField("String", name, "\"$value\"") }
        }
    }
    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}
kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}
ksp {
    arg("room.schemaLocation", layout.buildDirectory.dir("room-schemas").get().asFile.absolutePath)
}
dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.savedstate)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    implementation(libs.androidx.room.runtime)
    ksp(libs.androidx.room.compiler)
    debugImplementation(libs.firebase.auth.debug)
    releaseImplementation(libs.firebase.auth.debug)
    releaseImplementation(libs.firebase.appcheck.playintegrity)
    debugImplementation(libs.play.billing)
    releaseImplementation(libs.play.billing)
}

// No release signing, upload, network integrations or production credentials in FP-03.
