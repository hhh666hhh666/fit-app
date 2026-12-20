plugins {
    alias(libs.plugins.application)
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

val nativeVersion = "0.1.0"
val endpoint = providers.gradleProperty("fitApi").orElse("http://10.0.2.2:8083/api").get().trimEnd('/')
require(Regex("""https?://[a-zA-Z0-9.-]+(:\d+)?/api""").matches(endpoint)) { "fitApi 须为包含 /api 的服务地址" }
android {
    namespace = "com.fitapp.nativeapp"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.fitapp.nativeapp"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = nativeVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "API", "\"$endpoint\"")
    }
    buildTypes {
        create("qa") {
            initWith(getByName("release"))
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("notes"))
    packaging.resources.excludes += setOf("META-INF/AL2.0","META-INF/LGPL2.1")
}
val notesFile = rootProject.file("CHANGELOG.md")
val copyNotes by tasks.registering(Copy::class) {
    from(notesFile)
    into(layout.buildDirectory.dir("notes"))
    inputs.property("nativeVersion", nativeVersion)
    doFirst {
        val versions = notesFile.readLines().filter { it.startsWith("## ") }.map { it.removePrefix("## ") }
        require(versions.firstOrNull() == nativeVersion && versions.distinct() == versions &&
            versions.all { it.matches(Regex("""\d+\.\d+\.\d+""")) }) { "检查原生发布说明和版本号" }
    }
}
tasks.named("preBuild") { dependsOn(copyNotes) }
tasks.matching { it.name == "preReleaseBuild" || it.name == "preQaBuild" }.configureEach {
    doFirst { require(endpoint.startsWith("https://")) { "QA 和正式构建须通过 fitApi 指定 HTTPS 地址" } }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:${libs.versions.compose.get()}")
    implementation(bom)
    androidTestImplementation(bom)
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.room:room-ktx:${libs.versions.room.get()}")
    ksp("androidx.room:room-compiler:${libs.versions.room.get()}")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("io.coil-kt:coil-compose:${libs.versions.coil.get()}")
    implementation("io.coil-kt:coil-gif:${libs.versions.coil.get()}")
    implementation("androidx.media3:media3-exoplayer:${libs.versions.media.get()}")
    implementation("androidx.media3:media3-ui:${libs.versions.media.get()}")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
