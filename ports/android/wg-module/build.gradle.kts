import java.security.MessageDigest
import java.nio.file.Files
import java.io.File

plugins { id("com.android.application") }
val stage = file(requireNotNull(providers.gradleProperty("wgBackendStage").orNull))
require(providers.gradleProperty("wgBackendCandidateGate").orNull == "true")
val receipt = groovy.json.JsonSlurper().parse(stage.resolve("receipt.json")) as Map<*, *>
val runtime = stage.resolve("wg-backend.aar")
val p1Candidate = providers.gradleProperty("p1WgCandidate").orNull == "true"
val p2Candidate = providers.gradleProperty("p2WgCandidate").orNull == "true"
val ownerIsolationCandidate = receipt["vpnOwnerIsolation"].toString() == "1"
val releaseAllowed=providers.gradleProperty("historicalCsqttReleaseReceipt").orNull?.let {path->
    val proofFile=file(path)
    val digest=MessageDigest.getInstance("SHA-256").digest(proofFile.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}
    require(digest==providers.gradleProperty("historicalCsqttReleaseSha256").orNull)
    val proof=groovy.json.JsonSlurper().parse(proofFile) as Map<*,*>
    require(proof["state"]=="P2_RELEASE_PROMOTION_READY"&&proof["versionName"]=="0.6"&&proof["versionCode"].toString()=="10043")
    require(proof["retainedPrimaryRuntimeChecks"].toString()=="81"&&proof["acceptedPrimaryManifestSha256"]=="538e2e2ce30591f27172017c4e7b40e4d0a03eaad35108e4cc897abb0135f5c0")
    true
}?:false
require(!(p1Candidate && p2Candidate)) { "P1/P2 candidate authorities cannot be mixed" }
if (ownerIsolationCandidate) {
    require(!p1Candidate && !p2Candidate)
    require(receipt["hostEvidenceSha256"].toString().matches(Regex("[0-9a-f]{64}")))
    require(receipt["managedDnsContract"] == "owned_kernel_dns_nat_v1" &&
        receipt["packetPipeContract"] == "owned_unix_dgram_v1" &&
        receipt["executedPipeCases"].toString() == "6" &&
        (receipt["encryptedPipeProtocols"] as? List<*>)?.map { it.toString() }?.sorted() == listOf("AWG3", "AWG3_1", "WG"))
}
if (p2Candidate) {
    val wgGatePath=providers.gradleProperty("wgP2SourceReadyReceipt").orNull
    val wgGateHash=providers.gradleProperty("wgP2SourceReadySha256").orNull
    require((wgGatePath==null)==(wgGateHash==null)) { "WG readiness path and SHA must be supplied together" }
    val gateFile=file(requireNotNull(wgGatePath ?: providers.gradleProperty("p2SourceReadyReceipt").orNull))
    val gateSha=requireNotNull(wgGateHash ?: providers.gradleProperty("p2SourceReadySha256").orNull)
    require(gateSha.matches(Regex("[0-9a-f]{64}")) && gateFile.isAbsolute && gateFile.isFile &&
        gateFile.absoluteFile.normalize()==gateFile.canonicalFile && !Files.isSymbolicLink(gateFile.toPath()) &&
        gateFile.canonicalFile.parentFile==rootProject.file("coordination").canonicalFile &&
        gateFile.name in setOf("p2-progress-2026-10-20.json", "p2-expansion-2026-10-21.json") && gateFile.length() in 1L..262144L)
    val bytes=gateFile.readBytes()
    require(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}==gateSha)
    val gate=groovy.json.JsonSlurper().parse(bytes) as Map<*, *>
    require(gate["priority"].toString()=="2" &&
        listOf("sourceReady","readyForBuild","allowCommonVerification","nativeSourceReady","allowNativeCandidateBuild","allowApkBuild").all {gate[it]==true})
    if (gateFile.name == "p2-expansion-2026-10-21.json") {
        require(!releaseAllowed)
        val current = groovy.json.JsonSlurper().parse(rootProject.file("coordination/current.json")) as Map<*, *>
        require(current["activeBatch"] == gateFile.name)
        require(gate["verificationAuthority"]=="human-20261021-expanded-p2-whole-source-before-common-verification" &&
            gate["commonRecipe"]=="maintenance/Build-ExpandedP2Common.ps1")
        val tasks = (gate["tasks"] as List<*>).map { it as Map<*, *> }
        require(tasks.map { it["id"].toString() }.sorted() == listOf("51","52","53","54","55","56","57") &&
            tasks.all { it["source"] == "ready" })
    } else {
        require(gate["verificationAuthority"]=="human-20261020-p2-whole-source-before-common-verification")
        val items=(gate["items"] as List<*>).map {it as Map<*, *>}
        require(items.map {it["id"].toString()}.sorted()==listOf("11","2","20","6","7") && items.all {it["sourceReady"]==true})
    }
    require(receipt["priority"].toString()=="2" && receipt["sourceReadySha256"]==gateSha &&
        receipt["packetPipeContract"]=="owned_unix_dgram_v1" && receipt["executedPipeCases"].toString()=="6" &&
        (receipt["encryptedPipeProtocols"] as? List<*>)?.map { it.toString() }?.sorted()==listOf("AWG3","AWG3_1","WG")) { "Exact source-bound new WG pipe native candidate required" }
}
if (p1Candidate) {
    require(receipt["managedDnsContract"] == "owned_kernel_dns_nat_v1") { "No managed DNS declaration on legacy native artifacts" }
    val gateFile = file(requireNotNull(providers.gradleProperty("p1SourceReadyReceipt").orNull))
    val gateSha = requireNotNull(providers.gradleProperty("p1SourceReadySha256").orNull)
    require(gateSha.matches(Regex("[0-9a-f]{64}")) && gateFile.isAbsolute &&
        gateFile.absoluteFile.normalize() == gateFile.canonicalFile &&
        gateFile.canonicalFile.parentFile == rootProject.file("coordination").canonicalFile &&
        gateFile.name.matches(Regex("p1-progress-[0-9]{4}-[0-9]{2}-[0-9]{2}\\.json")) &&
        !Files.isSymbolicLink(gateFile.toPath()) && gateFile.isFile && gateFile.length() in 1L..262144L)
    val bytes = gateFile.readBytes()
    require(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) } == gateSha)
    val gate = groovy.json.JsonSlurper().parse(bytes) as Map<*, *>
    require(gate["priority"].toString() == "1" && listOf("sourceReady", "readyForBuild", "allowCommonVerification", "nativeSourceReady", "allowNativeCandidateBuild", "allowApkBuild").all { gate[it] == true }) {
        "Whole-P1 source/native/common packaging gates must all be open"
    }
    // This generated candidate is NOT public acceptance. The normal manifest
    // remains marker-free, and ordinary invocations cannot enable these paths.
}
require(receipt["state"] == "built_awaiting_native_and_device_gates")
require(receipt["upstreamCommit"] == "64065e6826ad82aa28429dd829c1c65f29b7f6c9")
require(MessageDigest.getInstance("SHA-256").digest(runtime.readBytes()).joinToString("") { "%02x".format(it.toInt() and 255) } == receipt["aarSha256"])
val flowStage=providers.gradleProperty("wgFlowStage").orNull?.let {value ->
    require(p2Candidate&&!releaseAllowed&&receipt["packetRelayContract"]=="owned_socks5_udp_relay_v1") {
        "WG flow requires the P2 debug candidate with source-bound relay evidence"
    }
    val folder=file(value)
    val buildRoot=file("D:/MCRF/Builds/Android").canonicalFile
    val snapshotRoot=rootProject.file(".native-stages").canonicalFile
    require(folder.isAbsolute&&folder.absoluteFile.normalize()==folder.canonicalFile&&folder.parentFile in setOf(buildRoot,snapshotRoot)&&
        folder.name.matches(Regex("wg-flow-[0-9a-f]{32}"))&&folder.isDirectory) {"Exact WG flow stage required"}
    fun digest(input:File)=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}
    fun checkChild(input:File,expectedSha:Any?,expectedSize:Any?) {
        require(input.isFile&&input.absoluteFile==input.canonicalFile&&input.length()==expectedSize.toString().toLong()&&digest(input)==expectedSha)
    }
    val proofFile=folder.resolve("receipt.json")
    require(proofFile.isFile&&proofFile.absoluteFile==proofFile.canonicalFile&&proofFile.length() in 1L..65536L)
    val proof=groovy.json.JsonSlurper().parse(proofFile) as Map<*,*>
    require(proof["state"]=="COMPILED_NOT_EXECUTED"&&proof["capability"]=="owned_wg_flow_adapter_v1")
    require(proof["peerProof"]=="owned_socks_peer_proof_v1"&&receipt["packetRelayPeerProof"]=="owned_socks_peer_proof_v1")
    val source=proof["source"] as Map<*,*>
    require(source.keys==setOf("go.mod","go.sum","adapter.go","socks.go","udp.go","cmd/wgflow/main.go"))
    source.forEach { (name,sha) ->
        require(digest(file("../transports/wg-flow-adapter/$name"))==sha&&digest(folder.resolve("source/$name"))==sha)
    }
    val artifacts=(proof["artifacts"] as List<*>).map {it as Map<*,*>}
    require(artifacts.map {it["abi"]}.sortedBy {it.toString()}==listOf("arm64-v8a","armeabi-v7a","x86_64"))
    artifacts.forEach {it -> checkChild(folder.resolve("jni/${it["abi"]}/libwgflow.so"),it["sha256"],it["bytes"])}
    val notices=(proof["notices"] as List<*>).map {it as Map<*,*>}
    require(notices.isNotEmpty()&&notices.map {it["name"]}.distinct().size==notices.size)
    notices.forEach {it ->
        val name=it["name"].toString()
        require(name.matches(Regex("[A-Za-z0-9_.-]{1,140}"))&&!name.startsWith('.'))
        checkChild(folder.resolve("assets/licenses/wg-flow/$name"),it["sha256"],it["bytes"])
    }
    folder
}
val flowRelease = providers.gradleProperty("wgFlowReleaseReceipt").orNull?.let { path ->
    require(p2Candidate && !releaseAllowed)
    val releaseFlow=requireNotNull(flowStage)
    val proofFile=file(path)
    require(proofFile.isFile && proofFile.absoluteFile.normalize()==proofFile.canonicalFile &&
        !Files.isSymbolicLink(proofFile.toPath()) && proofFile.length() in 1L..65536L)
    fun digest(file:File)=MessageDigest.getInstance("SHA-256").digest(file.readBytes())
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    require(digest(proofFile)==providers.gradleProperty("wgFlowReleaseSha256").orNull)
    val proof=groovy.json.JsonSlurper().parse(proofFile) as Map<*, *>
    require(proof["versionCode"].toString()=="7" && proof["backendSha256"]==digest(runtime) &&
        proof["flowReceiptSha256"]==digest(releaseFlow.resolve("receipt.json")))
    val cases=proof["cases"] as Map<*, *>
    val expected=mapOf(
        "wg-default-exit" to "PASS Android socks -> wg default-exit",
        "wg-default-exit-a-down" to "PASS Android Steer default-exit-a-down",
        "wg-default-exit-b-down" to "PASS Android Steer default-exit-b-down",
        "awg3-default-exit" to "PASS Android socks -> awg3 default-exit",
        "awg31-default-exit" to "PASS Android socks -> awg31 default-exit"
    )
    require(cases.keys==expected.keys)
    expected.forEach { (name,marker) ->
        val log=proofFile.parentFile.resolve("10424-owned-steer-$name.log")
        require(log.isFile && log.absoluteFile==log.canonicalFile && log.length() in 1L..262144L &&
            digest(log)==cases[name] && log.useLines { lines->lines.any { it.startsWith(marker) } }) {
            "WG v7 HTTPS acceptance missing for $name"
        }
    }
    true
} ?: false

android {
    namespace = "org.mcrf.engines.wg"
    compileSdk = 34
    defaultConfig {
        applicationId = "org.mcrf.engines.wg"
        minSdk = 29
        targetSdk = 34
        versionCode = if (flowStage!=null) 7 else if (ownerIsolationCandidate) 6 else if (p2Candidate && releaseAllowed) 5 else if (p2Candidate) 4 else if (p1Candidate) 3 else 2
        versionName = if (flowRelease) "0.1.0-mcrf.7" else if (flowStage!=null) "0.1.0-flow-candidate.7" else if (ownerIsolationCandidate) "0.1.0-owner-candidate.6" else if (p2Candidate && releaseAllowed) "0.1.0-mcrf.5" else if (p2Candidate) "0.1.0-p2-candidate.4" else if (p1Candidate) "0.1.0-p1-candidate.3" else "0.1.0-candidate.2"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
    sourceSets.getByName("main").java.srcDir("../transports/wg-backend/android/src")
    if (p1Candidate) listOf("debug", "release").forEach { sourceSets.getByName(it).manifest.srcFile("src/p1Candidate/AndroidManifest.xml") }
    if (p2Candidate) (if(releaseAllowed)listOf("debug","release") else listOf("debug")).forEach {sourceSets.getByName(it).manifest.srcFile("src/p2Candidate/AndroidManifest.xml")}
    if (ownerIsolationCandidate) listOf("debug", "release").forEach { sourceSets.getByName(it).manifest.srcFile("src/p2Candidate/AndroidManifest.xml") }
    if(flowStage!=null) (if(flowRelease)listOf("debug","release") else listOf("debug")).forEach { variant ->
        sourceSets.getByName(variant).apply {
            manifest.srcFile("src/flowCandidate/AndroidManifest.xml")
            jniLibs.srcDir(flowStage.resolve("jni"))
            assets.srcDir(flowStage.resolve("assets"))
        }
    }
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = false } }
    buildTypes { release { if (project.findProperty("testRelease") == "true") signingConfig = signingConfigs.getByName("debug") } }
}
dependencies { compileOnly(project(":primary-spi")); implementation(files(runtime)) }
androidComponents.beforeVariants { variant -> if(p2Candidate && variant.buildType!="debug"&&!releaseAllowed&&!flowRelease)variant.enable=false }
androidComponents.onVariants { variant ->
    if (providers.gradleProperty("compactEngineDex").orNull == "true")
        variant.packaging.dex.useLegacyPackaging.set(true)
}
