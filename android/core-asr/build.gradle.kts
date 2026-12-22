plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "me.kavishdevar.librepods.flow.asr"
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
        implementation("androidx.tracing:tracing:1.3.0")
        implementation("androidx.tracing:tracing-android:1.3.0")
        implementation("androidx.savedstate:savedstate:1.4.0")
        implementation("androidx.savedstate:savedstate-android:1.4.0")
        implementation("androidx.savedstate:savedstate-ktx:1.4.0")
        implementation("androidx.profileinstaller:profileinstaller:1.4.0")
    }
    implementation(libs.androidx.core.ktx)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
