import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Properties
import java.util.concurrent.TimeUnit

plugins {
    alias(libs.plugins.application)
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
    alias(libs.plugins.ksp)
}

val nativeVersion = "0.1.0"
val nativeCode = 1
val nativeId = "com.fitapp.nativeapp"
// First production pins and the version assignment require a separately reviewed change.
val productionOrigin = "https://fit.11-2.cn"
val testCode = providers.gradleProperty("updateTestCode").orElse("2").get().toInt()
require(testCode in 1..2100000000)
val testVersion = "0.1.$testCode"
val testTrust = providers.gradleProperty("updateTestTrust").orNull?.let { path ->
    Properties().apply {
        file(path).inputStream().use { load(it) }
        val allowed = setOf("apiOrigin", "signerSha256", "manifestKeys", "trustEpoch")
        require(allowed.containsAll(stringPropertyNames())) { "演练公开配置字段不符" }
    }
}
val testOrigin = testTrust?.getProperty("apiOrigin") ?: "https://updates.test.invalid"
val testSigner = testTrust?.getProperty("signerSha256").orEmpty()
val testKeys = testTrust?.getProperty("manifestKeys").orEmpty()
val testEpoch = testTrust?.getProperty("trustEpoch")?.toInt() ?: 1
if (testTrust != null) {
    val local = Regex("""https://(?:127\.0\.0\.1|10\.0\.2\.2):([1-9]\d{3,4})""").matchEntire(testOrigin)
    require(testOrigin == "https://updates.test.invalid" ||
        (local != null && local.groupValues[1].toInt() in 1024..65535)) { "演练只能访问指定隔离源" }
    require(Regex("[0-9a-f]{64}").matches(testSigner) && testEpoch > 0)
    val pins = testKeys.split(",")
    require(pins.size == 2 && pins.map { it.substringBefore(':') }.distinct().size == 2)
    val points = pins.map { pin ->
        require(Regex("""[A-Za-z0-9_-]{1,32}:[A-Za-z0-9+/]+={0,2}""").matches(pin))
        val encoded = Base64.getDecoder().decode(pin.substringAfter(':'))
        require(pin.substringAfter(':').startsWith("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE") &&
            Base64.getEncoder().encodeToString(encoded) == pin.substringAfter(':')) { "演练公钥必须为 P-256 SPKI" }
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded)) as ECPublicKey
        require(key.params.curve.field.fieldSize == 256 && key.encoded.contentEquals(encoded))
        key.w
    }
    require(points.distinct().size == 2) { "清单公钥与备用公钥必须不同" }
}
val repairRole = providers.gradleProperty("updateTestRepairRole").orNull
val repairPath = providers.gradleProperty("updateTestRepairPlan").orNull
val httpsInputs = providers.gradlePropertiesPrefixedBy("updateTestHttps").get()
val allowedTestInputs = setOf("updateTestCode", "updateTestTrust", "updateTestRepairRole",
    "updateTestRepairPlan", "updateTestRepairInputs") + httpsInputs.keys
require(allowedTestInputs.containsAll(providers.gradlePropertiesPrefixedBy("updateTest").get().keys)) {
    "演练构建参数不符"
}
val httpsSha256 = httpsInputs["updateTestHttpsSha256"].orEmpty()
val httpsRound = httpsInputs["updateTestHttpsRound"].orEmpty()
val isolatedHttps = httpsInputs.isNotEmpty()
if (isolatedHttps) {
    val allowed = setOf("assembleUpdateTest", "testUpdateTestUnitTest", "verifyUpdateTestRepair")
    val requested = gradle.startParameter.taskNames
    require(requested.isNotEmpty() && requested.all { it.removePrefix(":app:") in allowed }) {
        "隔离 HTTPS 输入仅供专用的 updateTest 任务使用"
    }
    require(httpsInputs.keys == setOf("updateTestHttps", "updateTestHttpsSha256", "updateTestHttpsRound") &&
        repairRole != null && testOrigin.startsWith("https://127.0.0.1:") &&
        Regex("[0-9a-f]{64}").matches(httpsSha256) && Regex("[0-9a-f]{32}").matches(httpsRound)) {
        "隔离 HTTPS 必须指定演练角色、回环源、描述、登记摘要及轮次"
    }
}
if (repairRole != null || repairPath != null) {
    val tasks = gradle.startParameter.taskNames
    require(tasks.isNotEmpty() && tasks.all { "UpdateTest" in it.substringAfterLast(':') }) {
        "修复演练参数仅供独立的 updateTest 任务使用"
    }
    require(testTrust != null && when (repairRole) {
        "A" -> testCode == 2 && testEpoch == 1 && repairPath == null
        "B" -> testCode == 3 && testEpoch == 2 && !repairPath.isNullOrBlank()
        "C" -> testCode == 4 && testEpoch == 2 && repairPath == null
        else -> false
    }) { "演练角色、版本、代次或修复计划不符" }
}
// The legacy drill can use the very same loopback origin. Only the full HTTPS recipe selects R9.
val testSuffix = if (isolatedHttps) ".repair9.updateTest" else ".updateTest"
val testApplicationId = nativeId + testSuffix
val testLabel = if (isolatedHttps) "Fit R9 升级演练" else "Fit Native 升级演练"

// Snapshot once so the packaged bytes and the DEX constant always come from the same read.
fun readAsset(path: String, kind: String): ByteArray {
    val input = file(path).toPath()
    require(Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS) && input.toRealPath() == input) {
        "需要独立的${kind}文件"
    }
    return Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(16385) }.also {
        require(it.size in 1..16384) { "${kind}须为 1 至 16384 字节" }
        it.decodeToString(throwOnInvalidSequence = true)
    }
}
fun digest(bytes: ByteArray) =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
val repairBytes = repairPath?.let {
    val bytes = readAsset(it, "修复计划")
    val target = """"scope":"$testOrigin/$testApplicationId/stable","signerSha256":"$testSigner","""
    require(Regex("""\{"schema":1,"id":"[0-9a-f]{32}",""" + Regex.escape(target)).matchesAt(bytes.decodeToString(), 0)) {
        "修复计划与演练目标不符"
    }
    bytes
}
val repairSha256 = repairBytes?.let { digest(it) }.orEmpty()

// All values have a bounded ASCII representation. Match the entire ordered document,
// including the independently approved scope, before passing any bytes to the X.509 parser.
val httpsBytes = httpsInputs["updateTestHttps"]?.let { path ->
    require(File(path).isAbsolute) { "需要 HTTPS 描述绝对路径" }
    val bytes = readAsset(path, "HTTPS 描述")
    require(digest(bytes) == httpsSha256) { "HTTPS 描述与登记摘要不符" }
    val der = "([A-Za-z0-9+/]{1,5464}={0,2})"
    val hash = "([0-9a-f]{64})"
    val seconds = "([1-9][0-9]{0,11})"
    val prefix = """{"schema":1,"roundId":"$httpsRound","applicationId":"$testApplicationId","apiOrigin":"$testOrigin","channel":"stable","""
    val format = Regex(Regex.escape(prefix) +
        """"caDer":"$der","leafDer":"$der","caSha256":"$hash","leafSha256":"$hash","notBefore":$seconds,"notAfter":$seconds\}""")
    val fields = requireNotNull(format.matchEntire(bytes.decodeToString())) { "HTTPS 描述格式、轮次或目标无效" }
    val (ca, leaf, caHash, leafHash, start, end) = fields.destructured
    fun certificate(encoded: String, expected: String): X509Certificate {
        val raw = Base64.getDecoder().decode(encoded)
        require(raw.size in 1..4096 && digest(raw) == expected) { "HTTPS 证书长度或摘要不符" }
        val cert = CertificateFactory.getInstance("X.509").generateCertificate(raw.inputStream()) as X509Certificate
        val key = Base64.getEncoder().encodeToString(cert.publicKey.encoded)
        require(testKeys.split(',').none { it.substringAfter(':') == key }) { "HTTPS 禁止复用清单公钥" }
        return cert
    }
    certificate(ca, caHash)
    val server = certificate(leaf, leafHash)
    require(start.toLong() >= server.notBefore.toInstant().epochSecond &&
        end.toLong() <= server.notAfter.toInstant().epochSecond &&
        Instant.now().epochSecond in start.toLong() until end.toLong()) { "HTTPS 授权时段无效" }

    // Use the same public-certificate checks as the independent collector, with the build JDK.
    val verifier = rootProject.file("../scripts/native-release/https/Certificates.java")
    val process = ProcessBuilder(File(System.getProperty("java.home"), "bin/java").absolutePath,
        "--class-path", verifier.parent, verifier.absolutePath)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    try {
        process.outputStream.use { it.write("$ca\n$leaf".toByteArray()) }
        require(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0 &&
            process.inputStream.bufferedReader().use { it.readText() }.trim() == "OK") { "HTTPS 证书链无效" }
    } finally {
        process.destroyForcibly()
    }
    bytes
}
val endpoint = providers.gradleProperty("fitApi").orElse("http://10.0.2.2:8083/api").get().trimEnd('/')
require(Regex("""https?://[a-zA-Z0-9.-]+(:\d+)?/api""").matches(endpoint)) { "fitApi 须为包含 /api 的服务地址" }
android {
    namespace = "com.fitapp.nativeapp"
    compileSdk = 34
    defaultConfig {
        applicationId = nativeId
        minSdk = 26
        targetSdk = 34
        versionCode = nativeCode
        versionName = nativeVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "API", "\"$endpoint\"")
        buildConfigField("boolean", "NATIVE_UPDATES_ENABLED", "false")
        buildConfigField("String", "UPDATE_SIGNER_SHA256", "\"\"")
        buildConfigField("String", "UPDATE_KEYS", "\"\"")
        buildConfigField("String", "UPDATE_REPAIR_ROLE", "\"\"")
        buildConfigField("String", "UPDATE_REPAIR_SHA256", "\"\"")
        buildConfigField("String", "UPDATE_HTTPS_SHA256", "\"\"")
        buildConfigField("String", "UPDATE_HTTPS_ROUND", "\"\"")
        buildConfigField("int", "UPDATE_TRUST_EPOCH", "1")
        resValue("string", "fit_app_label", "Fit App Native")
    }
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
            resValue("string", "fit_app_label", "Fit Native Debug")
        }
        getByName("release") {
            buildConfigField("String", "API", "\"$productionOrigin/api\"")
        }
        create("qa") {
            initWith(getByName("release"))
            applicationIdSuffix = ".qa"
            buildConfigField("String", "API", "\"$endpoint\"")
            resValue("string", "fit_app_label", "Fit Native QA")
            isDebuggable = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
        create("updateTest") {
            initWith(getByName("release"))
            applicationIdSuffix = testSuffix
            matchingFallbacks += "release"
            resValue("string", "fit_app_label", testLabel)
            // A literal keeps the verified R9 install prompt independent of resource qualifiers.
            manifestPlaceholders["fitAppLabel"] = if (isolatedHttps) testLabel else "@string/fit_app_label"
            buildConfigField("String", "API", "\"$testOrigin/api\"")
            buildConfigField("boolean", "NATIVE_UPDATES_ENABLED", (testTrust != null).toString())
            buildConfigField("String", "UPDATE_SIGNER_SHA256", "\"$testSigner\"")
            buildConfigField("String", "UPDATE_KEYS", "\"$testKeys\"")
            buildConfigField("String", "UPDATE_REPAIR_ROLE", "\"${repairRole.orEmpty()}\"")
            buildConfigField("String", "UPDATE_REPAIR_SHA256", "\"$repairSha256\"")
            buildConfigField("String", "UPDATE_HTTPS_SHA256", "\"$httpsSha256\"")
            buildConfigField("String", "UPDATE_HTTPS_ROUND", "\"$httpsRound\"")
            buildConfigField("int", "UPDATE_TRUST_EPOCH", "$testEpoch")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    for (variant in listOf("debug", "qa", "release", "updateTest")) {
        sourceSets[variant].assets.srcDir(layout.buildDirectory.dir("notes/$variant"))
    }
    packaging.resources.excludes += setOf("META-INF/AL2.0","META-INF/LGPL2.1")
}
androidComponents.onVariants(androidComponents.selector().withBuildType("updateTest")) { variant ->
    variant.outputs.forEach { it.versionName.set(testVersion); it.versionCode.set(testCode) }
}

// Run only after the drill signs C. JavaExec has no outputs to reuse across rounds.
providers.gradleProperty("updateTestRepairInputs").orNull?.let { samples ->
    require(repairRole == "C" && samples.isNotBlank())
    tasks.register<JavaExec>("verifyUpdateTestRepair") {
        classpath = tasks.named<Test>("testUpdateTestUnitTest").get().classpath
        mainClass.set("com.fitapp.nativeapp.update.RepairInteropKt")
        args(samples)
        maxHeapSize = "192m"
    }
}

val notesFile = rootProject.file("CHANGELOG.md")
val checkNativeNotes by tasks.registering {
    inputs.file(notesFile)
    inputs.property("nativeVersion", nativeVersion)
    inputs.property("nativeCode", nativeCode)
    doLast {
        require(nativeCode in 1..2100000000)
        val history = notesFile.readText().replace("\r\n", "\n").split(Regex("(?m)^## ")).drop(1)
        val versions = history.map { it.substringBefore('\n').trim() }
        require(versions.firstOrNull() == nativeVersion)
        val numeric = versions.map { version ->
            require(Regex("""(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}""").matches(version))
            version.split(".").map(String::toInt)
        }
        require(numeric.zipWithNext().all { (a, b) -> (0..2).firstOrNull { a[it] != b[it] }?.let { a[it] > b[it] } == true })
        history.forEach {
            val text = it.substringAfter('\n', "").substringBefore("\n### 开发细节").trim()
            require(text.codePointCount(0, text.length) in 1..2000 && !text.contains("://") && !text.contains("### "))
        }
    }
}
tasks.named("preBuild") { dependsOn(checkNativeNotes) }
tasks.matching { it.name == "preQaBuild" }.configureEach { doFirst { require(endpoint.startsWith("https://")) { "QA 需要 HTTPS" } } }
listOf("debug", "qa", "release", "updateTest").forEach { flavor ->
    val title = flavor.replaceFirstChar { it.uppercase() }
    val dir = layout.buildDirectory.dir("notes/$flavor")
    val assets = mapOf("repair-plan.json" to repairBytes, "isolated-https.json" to httpsBytes)
        .mapValues { (_, bytes) -> if (flavor == "updateTest") bytes else null }
    val write = tasks.register("write${title}Notes") {
        dependsOn(checkNativeNotes)
        inputs.file(notesFile)
        inputs.properties(mapOf("flavor" to flavor, "testVersion" to testVersion,
            "origin" to testOrigin, "signer" to testSigner, "keys" to testKeys, "epoch" to testEpoch))
        if (flavor == "updateTest") {
            inputs.property("applicationId", testApplicationId)
            inputs.property("appLabel", testLabel)
            inputs.property("repairRole", repairRole.orEmpty())
            inputs.property("repairSha256", repairSha256)
            inputs.property("httpsSha256", httpsSha256)
            inputs.property("httpsRound", httpsRound)
        }
        outputs.dir(dir)
        // Gradle can ignore newly added files in an existing output directory.
        outputs.upToDateWhen {
            assets.all { (name, bytes) -> dir.get().file(name).asFile.exists() == (bytes != null) }
        }
        doLast {
            val out = dir.get().asFile.apply { mkdirs() }
            val notes = out.resolve("CHANGELOG.md")
            // A local build directory can outlive a role or even an entire HTTPS round.
            assets.forEach { (name, bytes) ->
                val asset = out.resolve(name)
                Files.deleteIfExists(asset.toPath())
                if (bytes != null) asset.writeBytes(bytes)
            }
            if (flavor == "updateTest") {
                require(testTrust != null) { "指定 -PupdateTestTrust=<隔离演练公钥配置>" }
                notes.writeText("# 原生版本记录\n\n## $testVersion\n\n验证隔离环境的应用内升级。\n")
                val keys = testKeys.split(',').joinToString(",") { "\"$it\"" }
                out.resolve("native-update.json").writeText(
                    """{"applicationId":"$testApplicationId","apiOrigin":"$testOrigin","trustEpoch":$testEpoch,"signerSha256":"$testSigner","manifestKeys":[$keys],"enabled":true}"""
                )
            } else {
                notesFile.copyTo(notes, overwrite = true)
            }
        }
    }
    tasks.matching { it.name == "pre${title}Build" || it.name == "merge${title}Assets" }.configureEach {
        dependsOn(write)
    }
    tasks.matching { it.name == "merge${title}Assets" }.configureEach {
        doLast {
            val files = outputs.files.asFileTree.files
            for ((name, bytes) in assets) {
                val copies = files.filter { it.name.equals(name, ignoreCase = true) }
                require(if (bytes == null) copies.isEmpty() else {
                    val copy = copies.singleOrNull()
                    copy != null && copy.name == name && copy.parentFile in outputs.files.files &&
                        copy.length() == bytes.size.toLong() && copy.readBytes().contentEquals(bytes)
                }) { "合并后的 $name 数量、路径或内容不符" }
            }
        }
    }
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
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Standalone, non-deliverable H1 samples. This task never receives the TLS private key.
providers.gradleProperty("httpsInterop").orNull?.let { samples ->
    require(repairRole == null && httpsInputs.isEmpty() && samples.isNotBlank())
    tasks.register<JavaExec>("verifyIsolatedHttps") {
        classpath = tasks.named<Test>("testUpdateTestUnitTest").get().classpath
        mainClass.set("com.fitapp.nativeapp.update.HttpsInteropKt")
        args(samples)
        maxHeapSize = "192m"
    }
}
