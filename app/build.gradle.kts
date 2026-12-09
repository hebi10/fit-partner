import org.jetbrains.kotlin.gradle.dsl.JvmTarget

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
        release { isMinifyEnabled = false }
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
    debugImplementation(libs.androidx.room.runtime)
    add("kspDebug", libs.androidx.room.compiler)
    debugImplementation(libs.firebase.auth.debug)
    debugImplementation(libs.play.billing)
}

// No release signing, upload, network integrations or production credentials in FP-03.
