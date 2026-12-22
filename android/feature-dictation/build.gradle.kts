plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    compilerOptions {
        optIn.add("androidx.compose.material3.ExperimentalMaterial3ExpressiveApi")
    }
}

android {
    namespace = "me.kavishdevar.librepods.flow.dictation"
    compileSdk = 37
    buildToolsVersion = providers.gradleProperty("buildToolsVersion").getOrElse("36.0.0")

    defaultConfig {
        minSdk = 33
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.jvmArgs(
                "--add-opens=java.base/java.io=ALL-UNNAMED",
                "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
                "--add-opens=java.base/java.lang=ALL-UNNAMED",
                "--add-opens=java.base/java.util=ALL-UNNAMED",
            )
            it.maxHeapSize = "2g"
            providers.environmentVariable("ROBOLECTRIC_DEPS_DIR").orNull?.takeIf { it.isNotBlank() }?.let { dir ->
                it.systemProperty("robolectric.dependency.dir", dir)
            }
        }
    }
}

dependencies {
    constraints {
        implementation("androidx.collection:collection:1.5.0")
        implementation("androidx.lifecycle:lifecycle-common:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-common-jvm:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-runtime:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-runtime-android:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-runtime-ktx-android:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-viewmodel:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-viewmodel-android:2.11.0-rc01")
        implementation("androidx.lifecycle:lifecycle-viewmodel-savedstate:2.11.0-rc01")
        implementation("androidx.tracing:tracing:1.3.0")
        implementation("androidx.tracing:tracing-android:1.3.0")
        implementation("androidx.savedstate:savedstate:1.4.0")
        implementation("androidx.savedstate:savedstate-android:1.4.0")
        implementation("androidx.savedstate:savedstate-ktx:1.4.0")
        implementation("androidx.profileinstaller:profileinstaller:1.4.0")
        implementation("androidx.navigationevent:navigationevent:1.1.1")
        implementation("androidx.navigationevent:navigationevent-android:1.1.1")
        implementation("androidx.navigationevent:navigationevent-compose:1.1.1")
        implementation("androidx.navigationevent:navigationevent-compose-android:1.1.1")
        testImplementation("androidx.test.espresso:espresso-core:3.5.1")
        testImplementation("androidx.test.espresso:espresso-idling-resource:3.7.0")
    }
    api(project(":core-asr"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.backdrop)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
