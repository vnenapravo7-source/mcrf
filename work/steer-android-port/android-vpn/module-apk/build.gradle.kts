import java.security.MessageDigest
plugins { id("com.android.application") }

// The host verifies source metadata before creating the module classloader.
// Hash source paths and bytes, excluding all generated Android outputs.
val port = rootDir.parentFile
val inputsForModule = fileTree(port) {
    include("src/**", "build/**", "Android.bp", "LICENSE", "UPSTREAM_BASE.json")
    include("android-vpn/*.gradle.kts", "android-vpn/gradle.properties")
    for (part in listOf("core", "module-apk", "module-contract", "module-spi", "integration-helper")) {
        include("android-vpn/$part/src/main/**", "android-vpn/$part/*.gradle.kts", "android-vpn/$part/*.pro")
    }
}
val sourceDigest = MessageDigest.getInstance("SHA-256")
inputsForModule.files.sortedBy { it.relativeTo(port).invariantSeparatorsPath }.forEach { input ->
    sourceDigest.update(input.relativeTo(port).invariantSeparatorsPath.toByteArray())
    sourceDigest.update(0.toByte())
    sourceDigest.update(MessageDigest.getInstance("SHA-256").digest(input.readBytes()))
}
val sourceSha256 = sourceDigest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }

android {
    namespace = "org.mcrf.engines.steer"
    compileSdk = 34
    ndkVersion = "27.2.12479018"
    defaultConfig {
        manifestPlaceholders["steerSourceSha256"] = sourceSha256
        applicationId = "org.mcrf.engines.steer"
        minSdk = 29
        targetSdk = 34
        versionCode = 19
        versionName = "2.5.0-module-dev.19"
        buildConfigField("String", "CORE_CAPABILITIES", groovy.json.JsonOutput.toJson(file("../core/src/main/assets/steer-capabilities.json").readText()))
    }
    buildFeatures { buildConfig = true }
    // Main's accepted PathClassLoader uses PackageManager-extracted nativeLibraryDir.
    packaging { jniLibs { useLegacyPackaging = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation(project(":core"))
    // SPI identity belongs to the host parent loader. Never embed another copy.
    compileOnly(project(":module-spi"))
}
