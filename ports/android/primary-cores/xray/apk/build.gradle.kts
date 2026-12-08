import groovy.json.JsonSlurper

plugins {
    id("com.android.application") version "9.0.1"
}

require(providers.gradleProperty("xrayPrimaryCandidate").orNull == "true") {
    "Xray primary candidate requires its explicit standalone build gate."
}
val outputRoot = file(providers.gradleProperty("xrayPrimaryOutput").orNull
    ?: error("Supply a private build output directory.")).canonicalFile
require(!outputRoot.toPath().startsWith(rootProject.file("../../../../..").canonicalFile.toPath())) {
    "Xray primary APK outputs must stay outside the canonical workspace."
}
layout.buildDirectory.set(outputRoot.resolve("apk"))
project(":spi").layout.buildDirectory.set(outputRoot.resolve("spi"))
val stage = file(providers.gradleProperty("xrayPrimaryStage").orNull
    ?: error("Supply the exact isolated Xray primary AAR candidate stage.")).canonicalFile
val pinnedReceipt = "f7c2d7a4feb399a496e5095097fdf0bab4206a4b11374a044045fa0ff6b9d44d"
val reviewPin = providers.gradleProperty("xrayPrimaryReceiptSha256").orNull
val activeReceiptPin = reviewPin ?: pinnedReceipt
require(activeReceiptPin.matches(Regex("[0-9a-f]{64}"))) {"Supply the reviewed Xray candidate receipt SHA-256."}
val verifier = rootProject.file("../package_primary.py")
val python = providers.gradleProperty("xrayPrimaryPython").orElse("python")
val verifyArguments = listOf(python.get(), "-B", verifier.absolutePath, "verify", stage.absolutePath,
    "--receipt-sha256", activeReceiptPin)
val admission = providers.exec { commandLine(verifyArguments) }.standardOutput.asText.get()
require(admission.trim() == "Xray primary dual-ABI candidate verified") {
    "Xray primary candidate admission failed."
}
val receipt = JsonSlurper().parse(stage.resolve("receipt.json")) as Map<*, *>
val verifiedAbis = (receipt["abis"] as List<*>).map { it as String }
val requestedAbi = providers.gradleProperty("xrayPrimaryApkAbi").orNull
require(requestedAbi == null || requestedAbi in verifiedAbis) {
    "Requested Xray APK ABI is not present in the verified source receipt."
}
val apkAbis = requestedAbi?.let(::listOf) ?: verifiedAbis

val noticesDirectory = outputRoot.resolve("apk/generated/xray-primary-notices")
val notices = tasks.register<Sync>("stageXrayPrimaryNotices") {
    from(stage.resolve("LICENSE.Xray-core"))
    from(stage.resolve("LICENSE.Loyalsoldier"))
    into(noticesDirectory)
}
val verifyStagedInputs = tasks.register<Exec>("verifyXrayPrimaryCandidate") {
    commandLine(verifyArguments)
}
notices.configure { dependsOn(verifyStagedInputs) }

android {
    namespace = "org.mcrf.engines.xrayprimary"
    compileSdk = 34

    defaultConfig {
        applicationId = "org.mcrf.engines.xrayprimary"
        minSdk = 29
        targetSdk = 34
        versionCode = 9
        versionName = "0.1.0-candidate.9"
        ndk { abiFilters += apkAbis }
        manifestPlaceholders["artifactAbis"] = apkAbis.joinToString(",")
        manifestPlaceholders["sourceCommit"] = checkNotNull(receipt["sourceCommit"] as? String)
        manifestPlaceholders["sourceSha256"] = checkNotNull(receipt["stagedSourceSha256"] as? String)
        manifestPlaceholders["receiptSha256"] = activeReceiptPin
        manifestPlaceholders["dohContract"] = checkNotNull(receipt["dohContract"] as? String)
        manifestPlaceholders["wgExitContract"] = checkNotNull(receipt["wgExitContract"] as? String)
        manifestPlaceholders["trojanContract"] = checkNotNull(receipt["trojanContract"] as? String)
        manifestPlaceholders["vmessContract"] = checkNotNull(receipt["vmessContract"] as? String)
        manifestPlaceholders["fakeDnsContract"] = checkNotNull(receipt["fakeDnsContract"] as? String)
        manifestPlaceholders["awgExitContract"] = checkNotNull(receipt["awgExitContract"] as? String)
        manifestPlaceholders["addressRulesContract"] = checkNotNull(receipt["addressRulesContract"] as? String)
        manifestPlaceholders["fullProfileContract"] = checkNotNull(receipt["fullProfileContract"] as? String)
    }
    sourceSets.getByName("main").assets.directories.add(noticesDirectory.absolutePath)
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libxray_primary.so"
        }
    }
    buildTypes.getByName("release") {
        signingConfig = null
        isMinifyEnabled = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "r8-xray-primary.pro")
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("debug")) { it.enable = false }
}

dependencies {
    implementation(files(stage.resolve("runtime.aar"), stage.resolve("adapter.aar")))
    compileOnly(project(":spi"))
}

tasks.named("preBuild") { dependsOn(notices) }
