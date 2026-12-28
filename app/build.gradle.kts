plugins { id("com.android.application") }
android {
    namespace = "org.groovedl.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "org.groovedl.android"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("groovedlVersionCode").orNull?.toInt() ?: 13
        versionName = providers.gradleProperty("groovedlVersionName").orNull ?: "0.1.0-alpha13"
        testInstrumentationRunner = if(providers.gradleProperty("groovedlTestBuildType").orNull=="physicalPilot") "org.groovedl.android.PhaseGTlsBootstrapRunner" else "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        create("physicalPilot") {
            initWith(getByName("debug"))
            applicationIdSuffix=".physicalpilot"
            matchingFallbacks.add("debug")
        }
        create("pilot") {
            initWith(getByName("debug"))
            applicationIdSuffix=".pilot"
            matchingFallbacks.add("debug")
        }
    }
    testBuildType = providers.gradleProperty("groovedlTestBuildType").orNull ?: "debug"
    sourceSets.getByName("test").kotlin.srcDir("src/physicalPilotSharedTest/java")
    sourceSets.getByName("test").resources.srcDir(rootProject.file("tools/phase_g/fixtures"))
    if(testBuildType=="physicalPilot") {
        sourceSets.getByName("androidTest").java.setSrcDirs(emptyList<String>())
        sourceSets.getByName("androidTest").kotlin.setSrcDirs(listOf("src/physicalPilotAndroidTest/java","src/physicalPilotSharedTest/java"))
    }
    signingConfigs {
        getByName("debug") {
            val retainedKey = rootProject.file(".signing/debug.keystore")
            if (retainedKey.isFile) storeFile = retainedKey
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    testOptions { unitTests.isReturnDefaultValues = true }
}
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":server-client")) // Accepted sync engines; product composition keeps live resource access gated.
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.guava:guava:33.4.8-android")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}
