import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

plugins { id("com.android.application") }
// A release promotion requires the separately verified completed phone/runtime
// receipt. Merely supplying a historical native stage never enables publishing.
val historicalReleaseAllowed=providers.gradleProperty("historicalCsqttReleaseReceipt").orNull?.let {path->
    val receipt=file(path)
    val digest=MessageDigest.getInstance("SHA-256").digest(receipt.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    require(digest==providers.gradleProperty("historicalCsqttReleaseSha256").orNull)
    val proof=groovy.json.JsonSlurper().parse(receipt) as Map<*,*>
    require(proof["state"]=="P2_RELEASE_PROMOTION_READY"&&proof["versionCode"].toString()=="10043"&&proof["versionName"]=="0.6")
    require((proof["protocolTrafficPassed"] as List<*>).map {it.toString()}.sorted()==listOf("2.0","2.1.5","2.1.9","2.5"))
    require(proof["managementChecks"].toString()=="5"&&proof["accordionChecks"].toString()=="7")
    true
}?:false
// Signed local P3/P4 candidates need release packaging for device acceptance,
// not the consumed P2 publication grant. This explicitly forbids publication.
val p3p4HistoricalCandidateAllowed=providers.gradleProperty("p3p4CandidateReceipt").orNull?.let {path->
    val input=file(path)
    val sha=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    require(sha==providers.gradleProperty("p3p4CandidateSha256").orNull)
    val proof=groovy.json.JsonSlurper().parse(input) as Map<*,*>
    require(proof["authority"]=="human-20261023-finish-current-fixes-then-p3-p4"&&proof["publish"]==false)
    require(listOf("sourceReady","allowCommonVerification","allowApkBuild").all {proof[it]==true})
    val retainedOnly=(proof["userFixes26"] as? Map<*,*>)?.let {it["authority"] in setOf("human-20261026-four-ui-fixes-csqtt-analysis","human-20261026-bs-sites-vk-layout-polish")&&it["sourceReady"]==true}==true&&
        gradle.startParameter.taskNames.none {it.startsWith(":engines:")}
    require(proof["allowNativeCandidateBuild"]==true||retainedOnly)
    true
}?:false
abstract class StageEngineJni:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:Optional @get:InputDirectory abstract val additionalDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @get:Input abstract val libraries:org.gradle.api.provider.ListProperty<String>
    @TaskAction fun stage(){project.sync {from(inputDirectory);additionalDirectory.orNull?.let{from(it)};into(outputDirectory);libraries.get().forEach {include("*/$it")}}}
}
abstract class StageBsEngine:DefaultTask(){
    @get:InputFile abstract val gate:org.gradle.api.file.RegularFileProperty
    @get:Input abstract val gateSha:org.gradle.api.provider.Property<String>
    @get:InputFile abstract val verifier:org.gradle.api.file.RegularFileProperty
    @get:OutputDirectory abstract val jniDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val assetsDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){
        val scratch=temporaryDir.resolve("source-bound-bs")
        project.delete(scratch)
        val process=ProcessBuilder("python",verifier.get().asFile.absolutePath,"--gate",gate.get().asFile.absolutePath,
            "--sha256",gateSha.get(),"--stage",scratch.absolutePath).redirectErrorStream(true).start()
        val output=process.inputStream.bufferedReader().use{it.readText()}
        require(process.waitFor()==0){"BS native provenance refused: $output"}
        project.sync{from(scratch.resolve("jni"));into(jniDirectory)}
        project.sync{from(scratch.resolve("assets"));into(assetsDirectory)}
    }
}
abstract class StageEngineTelegramNotices:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){project.sync{from(inputDirectory){include("tgws-LICENSE","tgws-go-LICENSE","tgws-x-net-LICENSE");into("licenses")};into(outputDirectory)}}
}
abstract class StageEngineProviderNotices:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){project.sync{from(inputDirectory){include("OpenFlux-LICENSE");into("licenses")};into(outputDirectory)}}
}
abstract class StageEngineCsqtt25Notices:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:Optional @get:InputDirectory abstract val additionalDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){project.sync{from(inputDirectory){include("CSQTT-LICENSE","qwdtt-LICENSE","swg-panel-reference.json");into("licenses")};additionalDirectory.orNull?.let{from(it){include("swg-versions.json");into("licenses")}};into(outputDirectory)}}
}
abstract class StageEngineSwgNotices:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){project.sync{from(inputDirectory){include("wdtt-LICENSE","qwdtt-LICENSE");into("licenses")};into(outputDirectory)}}
}
abstract class StageEngineS3Notices:DefaultTask(){
    @get:InputDirectory abstract val inputDirectory:org.gradle.api.file.DirectoryProperty
    @get:OutputDirectory abstract val outputDirectory:org.gradle.api.file.DirectoryProperty
    @TaskAction fun stage(){project.sync{from(inputDirectory){include("**/*");into("licenses")};into(outputDirectory)}}
}
val optionalKinds=setOf("xray","tlscore")
val protocolKinds=setOf("protocols")
val primaryKinds=setOf("singbox","steer")
val telegramGate=providers.gradleProperty("tgwsNativeGate").orNull=="true"
val telegramNative=file("../app/src/main/jniLibs")
if(telegramGate){
    val receipt=groovy.json.JsonSlurper().parse(file("EngineUpdateTelegramStage.json")) as Map<*,*>
    require(receipt["version"].toString()=="1"&&receipt["kind"]=="tgws"&&receipt["api"].toString()=="1"&&receipt["cli"]=="port-v1"&&receipt["repository"]=="y0sy4/telegram-proxy"&&receipt["commit"]=="cc6b7928e7306509bdeefbb6e0e29f2a982bdb48")
    val files=(receipt["files"] as List<*>).map{it as Map<*,*>}
    require(files.size==3&&files.map{it["abi"]}.toSet()==setOf("arm64-v8a","armeabi-v7a","x86_64"))
    files.forEach{row->val binary=telegramNative.resolve("${row["abi"]}/libtgws.so")
        require(binary.isFile&&binary.length()==row["bytes"].toString().toLong())
        val hash=MessageDigest.getInstance("SHA-256").digest(binary.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
        require(hash==row["sha256"]){"TG WS existing native differs from reviewed stage receipt"}
    }
    val notices=(receipt["licenses"] as List<*>).map{it as Map<*,*>}
    require(notices.size==3&&notices.map{it["file"]}.toSet()==setOf("tgws-LICENSE","tgws-go-LICENSE","tgws-x-net-LICENSE"))
    notices.forEach{row->val name=row["file"].toString()
        require(name in setOf("tgws-LICENSE","tgws-go-LICENSE","tgws-x-net-LICENSE"))
        val input=file("../app/src/main/assets/licenses/$name")
        require(input.isFile&&input.length()==row["bytes"].toString().toLong())
        require(MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}==row["sha256"])
    }
}
val primaryStage=providers.gradleProperty("primaryCoreStage").orNull?.let {file(it)}
val primaryGate=providers.gradleProperty("primaryCoreNativeGate").orNull=="true"
val primaryDescriptors=if(primaryStage!=null){
    val primaryDirectory=requireNotNull(primaryStage)
    require(primaryGate){"Primary modules require explicit coordinator stage gate"}
    val receipt=groovy.json.JsonSlurper().parse(primaryDirectory.resolve("receipt.json")) as Map<*,*>
    require(receipt["version"].toString()=="1")
    (receipt["modules"] as Map<*,*>).also{modules->
    require(modules.isNotEmpty()&&modules.keys.all{it in setOf("sing-box","steer")})
    primaryKinds.filter{(if (it == "singbox") "sing-box" else it) in modules}.forEach {flavor->
        val id = if (flavor == "singbox") "sing-box" else "steer"
        val d=modules[id] as Map<*,*>
        val api = if (flavor == "singbox") "1" else "2"
        val entry = if (flavor == "singbox") "org.mcrf.engines.singbox.SingBoxEngine" else "org.mcrf.engines.steer.SteerEngine"
        require(d["spi"].toString()=="1"&&d["api"].toString()==api&&d["entry"]==entry)
        require(d["versionCode"].toString().toInt()>0&&d["moduleVersion"].toString().isNotBlank())
        val originalCarrier=d["originalCarrierContract"]
        require(originalCarrier==null || (flavor=="singbox"&&originalCarrier.toString()=="1"&&d["versionCode"].toString().toInt()>=10))
        require(d["sourceSha256"].toString().matches(Regex("[0-9a-f]{64}"))&&d["sourceRepository"].toString().isNotBlank()&&d["sourceVersion"].toString().isNotBlank())
        val abis=(d["abis"] as List<*>).map{it.toString()}
        val allowed = if (flavor == "singbox") setOf("arm64-v8a","armeabi-v7a","x86_64") else setOf("arm64-v8a","x86_64")
        require(abis.isNotEmpty()&&abis.distinct().size==abis.size&&allowed.containsAll(abis))
        val artifacts=d["artifacts"] as List<*>
        require(artifacts.size==2)
        listOf("runtime.aar","adapter.aar").forEach{name->
            val a=artifacts.map{it as Map<*,*>}.single{it["file"]==name}
            val input=primaryDirectory.resolve("$id/$name")
            require(input.isFile&&input.length()==a["bytes"].toString().toLong())
            val sha=MessageDigest.getInstance("SHA-256");input.inputStream().use{stream->val b=ByteArray(65536);while(true){val n=stream.read(b);if(n<0)break;sha.update(b,0,n)}}
            require(a["sha256"]==sha.digest().joinToString(""){"%02x".format(it.toInt()and 255)}){"Primary AAR digest mismatch"}
            ZipFile(input).use {zip->
                val native=zip.entries().asSequence().filter{!it.isDirectory&&it.name.startsWith("jni/")}.map{it.name}.toSet()
                val library = if (flavor == "singbox") "libbox.so" else "libsteer_vpn.so"
                // P049_TLS_SHARED_BEGIN
                val tls49=d["tls49"] as? Map<*,*>
                val helperHashes=tls49?.get("abiSha256") as? Map<*,*>
                if(tls49!=null) {
                    require(flavor=="steer"&&tls49.keys==setOf("library","abiSha256")&&tls49["library"]=="libmcrf_utls49.so")
                    require(helperHashes!=null&&helperHashes.keys==abis.toSet()&&helperHashes.values.all{it.toString().matches(Regex("[0-9a-f]{64}"))})
                }
                val libraries=setOf(library)+(if(tls49!=null)setOf("libmcrf_utls49.so") else emptySet<String>())
                require(native == if (name == "runtime.aar") abis.flatMap{abi->libraries.map{"jni/$abi/$it"}}.toSet() else emptySet<String>()){"Unexpected primary native payload"}
                if(name=="runtime.aar"&&tls49!=null)abis.forEach{abi->
                    val helper=requireNotNull(zip.getEntry("jni/$abi/libmcrf_utls49.so"))
                    val hash=zip.getInputStream(helper).use{MessageDigest.getInstance("SHA-256").digest(it.readBytes())}
                        .joinToString(""){"%02x".format(it.toInt()and 255)}
                    require(helperHashes!![abi]==hash){"Steer TLS helper digest mismatch"}
                }
                // P049_TLS_SHARED_END
                val classes=requireNotNull(zip.getEntry("classes.jar"))
                val names=zip.getInputStream(classes).use{stream->ZipInputStream(stream).use{jar->buildSet<String>{while(true){val item=jar.nextEntry?:break;add(item.name)}}}}
                if(name=="adapter.aar")require(entry.replace('.','/')+".class" in names)
                if(originalCarrier!=null) {
                    if(name=="adapter.aar")require("org/mcrf/engines/singbox/SingBoxOriginalCarrierPackets.class" in names)
                    else {
                        val requiredApi=setOf("mcrfOriginalCarrierPacketSchema","checkMcrfOriginalCarrierPacketEndpoint","registerMcrfOriginalCarrierPacketEndpoint")
                        val found=mutableSetOf<String>()
                        zip.getInputStream(classes).use {input->ZipInputStream(input).use {jar->
                            while(true) {val item=jar.nextEntry?:break
                                if(item.name in setOf("io/nekohasekai/libbox/Libbox.class","io/nekohasekai/libbox/CommandServer.class")) {
                                    val bytes=jar.readBytes().toString(Charsets.ISO_8859_1)
                                    requiredApi.filterTo(found){it in bytes}
                                }
                            }
                        }}
                        require(found==requiredApi){"Original carrier JNI APIs missing from runtime"}
                    }
                }
                require(names.none{it.startsWith("org/mcrf/engine/spi/v1/")&&it.endsWith(".class")}){"SPI must come from host, not duplicated by runtime or adapter"}
            }
        }
        val notices=d["licenses"] as List<*>
        require(notices.isNotEmpty()){"Primary core source/license notices required"}
        notices.forEach{item->val notice=item as Map<*,*>;val name=notice["file"].toString()
            require(name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")))
            val input=primaryDirectory.resolve("$id/licenses/$name")
            require(input.isFile&&input.length()==notice["bytes"].toString().toLong())
            val sha=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
            require(sha==notice["sha256"])
        }
    }}
}else emptyMap<Any,Any>()
val csqtt25Stage=providers.gradleProperty("csqtt25Stage").orNull?.let{file(it)}
val csqtt25Gate=providers.gradleProperty("csqtt25CandidateGate").orNull=="true"
// Additive input, admitted only with a rebuilt version-aware wrapper. The old
// 2.5.1 transport remains separately pinned by all existing stage gates.
val csqtt25VersionsStage=providers.gradleProperty("csqtt25VersionsStage").orNull?.let{root->
    require(csqtt25Gate&&csqtt25Stage!=null){"Versioned CSQTT inputs require a frozen wrapper stage"}
    val directory=file(root)
    val check=ProcessBuilder("python",file("../transports/swg/csqtt25/versioned_inputs.py").absolutePath,
        "--verify",directory.absolutePath,"--wrapper-stage",requireNotNull(csqtt25Stage).absolutePath).redirectErrorStream(true).start()
    val output=check.inputStream.bufferedReader().use{it.readText()}
    require(check.waitFor()==0){"CSQTT SWG 2.5.2/2.5.3 provenance refused: $output"}
    directory
}
val csqtt25Libraries=listOf("libcsqtt25.so","libcsqtt25_transport.so")+
    if(csqtt25VersionsStage!=null)listOf("libcsqtt252_transport.so")else emptyList()
val csqtt25LegacyNativePins=mapOf(
    "arm64-v8a" to "9dad51554bafb2e6cf386a48cc278fb08c434a78ece40baff00fb51f203b237c",
    "armeabi-v7a" to "ef3c6ef1bc4937e416cb53c1ef4e29de388c3bc6dc9f06643f89ec68a2715751",
    "x86_64" to "d3b1edf30235a879e745be8c60c3b155309f69fd3bf97e2426415c1de67a45ff")
val csqtt25NativePins=csqtt25Stage?.let {root->
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    if(receipt["workerNegotiationContract"]!=null||receipt["serverTunTxQueueContract"]!=null){
        require(csqtt25Gate){"Negotiated CSQTT2.5 requires the candidate gate"}
        val process=ProcessBuilder("python",file("../transports/swg/csqtt25/p3_abi_provenance.py").absolutePath,
            "--native",root.absolutePath).redirectErrorStream(true).start()
        val output=process.inputStream.bufferedReader().use{it.readText()}
        require(process.waitFor()==0){"CSQTT2.5 negotiated provenance refused: $output"}
        val verified=groovy.json.JsonSlurper().parseText(output) as Map<*,*>
        (verified["transportPins"] as Map<*,*>).map {it.key.toString() to it.value.toString()}.toMap()
            .also{require(it.keys==csqtt25LegacyNativePins.keys)}
    }else csqtt25LegacyNativePins
}?:csqtt25LegacyNativePins
val csqtt25StagedAbis=csqtt25Stage?.let {root->
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    (receipt["artifacts"] as List<*>).map {(it as Map<*,*>)["abi"].toString()}.toSet()
}?:emptySet()
csqtt25Stage?.let {root->
    require(csqtt25Gate){"CSQTT2.5 requires an explicit frozen native stage"}
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(receipt["kind"]=="csqtt25"&&receipt["state"]=="COMPILED_NOT_EXECUTED"&&receipt["sourceStable"]==true)
    val artifacts=(receipt["artifacts"] as List<*>).map{it as Map<*,*>}
    require(csqtt25StagedAbis==setOf("arm64-v8a")||csqtt25StagedAbis==csqtt25NativePins.keys)
    require(artifacts.size==csqtt25StagedAbis.size*2)
    csqtt25StagedAbis.forEach {abi->listOf("libcsqtt25.so","libcsqtt25_transport.so").forEach{name->
        val row=artifacts.single{it["abi"]==abi&&it["file"].toString().replace('\\','/').substringAfterLast('/')==name}
        val input=root.resolve("$abi/$name")
        require(input.isFile&&input.length()==row["bytes"].toString().toLong())
        val hash=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
        require(hash==row["sha256"]){"CSQTT2.5 stage digest mismatch"}
        if(name=="libcsqtt25_transport.so")require(hash==csqtt25NativePins.getValue(abi)){"Wrong swg-panel 2.5.1 generation/ABI"}
    }}
    listOf("CSQTT-LICENSE","qwdtt-LICENSE").forEach{require(root.resolve("licenses/$it").isFile)}
}
fun requireP3TurnPerformance(root:File,receipt:Map<*,*>,kind:String,gate:Boolean){
    if(receipt["p3PerformanceAuthority"]!=null){
        require(gate&&receipt["p3PerformanceAuthority"]=="human-20261023-finish-current-fixes-then-p3-p4")
        fun p3Digest(input:File):String {
            require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
            return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
        }
        require(p3Digest(root.resolve("source-manifest.json"))==receipt["sourceManifestSha256"])
        val preparedWdtt=root.resolve("prepared-wdtt-udp.json")
        if(kind=="wdtt"&&preparedWdtt.isFile&&receipt["socksUdpSourceOverlay"]!=null){
            val prepared=groovy.json.JsonSlurper().parse(preparedWdtt) as Map<*,*>
            require(prepared["sourceManifestSha256"]==receipt["sourceManifestSha256"]&&
                prepared["dependencyManifestSha256"]==p3Digest(root.resolve("dependency-manifest.json"))&&
                prepared["producerSha256"]==p3Digest(file("../transports/socks-owner/build_wdtt.py"))&&
                prepared["socksUdpSourceOverlay"]==receipt["socksUdpSourceOverlay"])
        }else{
            require(p3Digest(root.resolve("retained-baseline-receipt.json"))==receipt["baselineReceiptSha256"])
            val prepared=groovy.json.JsonSlurper().parse(root.resolve("prepared-p3-turn-source.json")) as Map<*,*>
            require(prepared["kind"]==kind&&prepared["state"]=="P3_TURN_SOURCE_PREPARED_NOT_COMPILED"&&prepared["sourceStable"]==true&&prepared["manifestSha256"]==receipt["sourceManifestSha256"]&&prepared["baselineReceiptSha256"]==receipt["baselineReceiptSha256"])
        }
        val hostFile=root.resolve("turn-performance-host-evidence.json")
        require(p3Digest(hostFile)==receipt["hostEvidenceSha256"])
        val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
        require(host["state"]=="PASS_P3_TURN_PERFORMANCE_HOST"&&host["kind"]==kind&&host["sourceManifestSha256"]==receipt["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
        val cases=(host["cases"] as List<*>).map {it.toString()}
        preparedWdtt.takeIf {kind=="wdtt"&&it.isFile}?.let {input->
            val prepared=groovy.json.JsonSlurper().parse(input) as Map<*,*>
            (prepared["foregroundProbeSource"] as? Map<*,*>)?.let {origin->
                require(receipt["foregroundProbeSource"]==origin&&receipt["packageVersionCode"].toString().toInt()>=11)
                require(p3Digest(root.resolve("prepared-canonical-wdtt.json"))==origin["preparedSha256"]&&
                    origin["canonicalHelperSha256"]==receipt["providerOptionsInputSha256"]&&
                    origin["mainSha256"]==receipt["masqueMainInputSha256"])
                require(cases.containsAll(listOf("TestWdttForegroundAccountProbeRequiresExactHostOptIn",
                    "TestMcrfWdttAccountReplyOwnedByCallAndNonce","TestMcrfWdttGuestDenialStopsTheRejectedCall",
                    "TestMcrfWdttPrivateAndroidNeverFallsBackToUntaggedProof")))
            }
        }
        require(cases.containsAll(listOf("TestMcrfRawMTUCeilingPreservesSmallerServerValue","TestMcrfIPRelayBuffersOnOwnedSocket","TestMcrfSOCKSAdmissionQueuesAndResumes",if(kind=="wdtt") "TestMcrfWdtt512ClientsAndOverflowBackpressure" else "TestMcrfRawMTUOnActualBulkUpload")))
        require(p3Digest(root.resolve("turn-performance-tests.jsonl"))==host["logSha256"])
    }
}
val csqttLegacyStage=providers.gradleProperty("csqttLegacyStage").orNull?.let{file(it)}
csqttLegacyStage?.let {root->
    require(providers.gradleProperty("csqttLegacyCandidateGate").orNull=="true"){"Legacy native requires explicit frozen pairing gate"}
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(receipt["kind"]=="csqtt"&&receipt["state"]=="COMPILED_NOT_EXECUTED"&&receipt["sourceStable"]==true&&receipt["captchaWaiterCapability"]=="csqtt-id48-v1")
    requireP3TurnPerformance(root,receipt,"csqtt",providers.gradleProperty("p3TurnPerformanceGate").orNull=="true")
    val artifacts=(receipt["artifacts"] as List<*>).map{it as Map<*,*>}
    require(artifacts.size==6)
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach{abi->
        listOf("libqwdtt.so","libcsqtt_transport.so").forEach{name->
            val row=artifacts.single{it["abi"]==abi&&it["file"].toString().replace('\\','/').substringAfterLast('/')==name}
            val input=root.resolve("$abi/$name")
            require(input.isFile&&input.length()==row["bytes"].toString().toLong())
            require(MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}==row["sha256"]){"Paired legacy native digest mismatch"}
        }
    }
    listOf("CSQTT-LICENSE","qwdtt-LICENSE").forEach{require(root.resolve("licenses/$it").isFile)}
}
val swgStages=listOf("qwdtt","wdtt").mapNotNull {kind->providers.gradleProperty("swg${kind.replaceFirstChar{it.uppercase()}}Stage").orNull?.let {kind to file(it)}}.toMap()
swgStages.forEach{(kind,root)->
    require(providers.gradleProperty("swgNativeCandidateGate").orNull=="true"){"Standalone native requires explicit frozen stage gate"}
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(receipt["kind"]==kind&&receipt["state"]=="COMPILED_NOT_EXECUTED"&&receipt["sourceStable"]==true)
    requireP3TurnPerformance(root,receipt,kind,providers.gradleProperty("p3TurnPerformanceGate").orNull=="true")
    val artifacts=(receipt["artifacts"] as List<*>).map{it as Map<*,*>};require(artifacts.size==3)
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach{abi->
        val row=artifacts.single{it["abi"]==abi&&(it["file"]?:it["path"]).toString().replace('\\','/').substringAfterLast('/')=="lib$kind.so"}
        val input=root.resolve("$abi/lib$kind.so")
        require(input.isFile&&input.length()==row["bytes"].toString().toLong())
        require(MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}==row["sha256"]){"Standalone native digest mismatch"}
    }
    require(root.resolve("licenses/$kind-LICENSE").isFile)
}
val historicalKinds=setOf("csqtt20","csqtt215")
// Release 2.0 admits the existing pinned package stages, without a consumed P2/P3 grant.
val release08HistoricalPackages=providers.gradleProperty("release08Receipt").orNull?.let {path->
    require(listOf("historicalCsqttReleaseReceipt","p3p4CandidateReceipt","release07Receipt","release073Receipt","release072Receipt").none {providers.gradleProperty(it).isPresent}){"2.0 requires its own source proof"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val input=file(path);require(digest(input)==providers.gradleProperty("release08Sha256").orNull)
    val proof=groovy.json.JsonSlurper().parse(input) as Map<*,*>
    require(proof["authority"]=="human-20261029-local-test-then-release08"&&proof["state"]=="SOURCE_READY"&&proof["publish"]==false)
    require(proof["versionName"]=="2.0"&&proof["versionCode"].toString()=="10065"&&proof["releaseType"]=="release"&&proof["groupedAffectedBuild"]==true)
    val source=file(proof["sourceManifest"].toString());require(digest(source)==proof["sourceManifestSha256"])
    val sources=(groovy.json.JsonSlurper().parse(source) as List<*>).map {it as Map<*,*>}
    require(sources.isNotEmpty()&&sources.map {it["path"]}.distinct().size==sources.size)
    sources.forEach {require(digest(file(it["path"].toString()))==it["sha256"])}
    val native=file(proof["nativeReceipt"].toString());require(digest(native)==proof["nativeReceiptSha256"])
    val receipt=groovy.json.JsonSlurper().parse(native) as Map<*,*>
    require(receipt["state"]=="AFFECTED_NATIVE_REBUILT"&&receipt["sourceManifestSha256"]==proof["sourceManifestSha256"])
    val packages=(receipt["historicalPackages"] as List<*>).map {it as Map<*,*>}
    require(packages.map {it["kind"].toString()}.sorted()==listOf("csqtt20","csqtt215"))
    packages.associate {row->
        require(row["rebuilt"]==false&&row["sourceStable"]==true)
        val bound=row["packageReceipt"] as Map<*,*>;val packageFile=file(bound["path"].toString())
        require(digest(packageFile)==bound["sha256"])
        val kind=row["kind"].toString()
        require(file(requireNotNull(providers.gradleProperty("${kind}Stage").orNull)).resolve("receipt.json").canonicalFile==packageFile.canonicalFile)
        val descriptor=groovy.json.JsonSlurper().parse(packageFile) as Map<*,*>
        require(descriptor["wrapperReceiptSha256"]==digest(requireNotNull(csqttLegacyStage).resolve("receipt.json")))
        require(descriptor["packageVersionCode"].toString()=="4")
        val generation=if(kind=="csqtt20")"2.0" else "2.1.5"
        require(descriptor["packageVersionName"]=="$generation-mcrf.performance.4")
        kind to descriptor
    }
}?:emptyMap()
val release08HistoricalCandidateAllowed=release08HistoricalPackages.keys==historicalKinds
val historicalStages=historicalKinds.mapNotNull {kind->providers.gradleProperty("${kind}Stage").orNull?.let {kind to file(it)}}.toMap()
val historicalDescriptors=historicalStages.mapValues {(kind,root)->
    require(providers.gradleProperty("historicalCsqttCandidateGate").orNull=="true"){"Historical CSQTT requires an explicit frozen stage"}
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    val generation = if (kind == "csqtt20") "2.0" else "2.1.5"
    val revision = if (kind == "csqtt20") "2ff8a1a4fbe031fb76b799e172dce25cfe1ca942" else "de7afc23cec7481f98845bf24fc8943af19b4cf8"
    require(d["state"]=="HISTORICAL_ENGINE_INPUTS_READY"&&d["sourceStable"]==true&&d["kind"]==kind&&d["generation"]==generation&&d["revision"]==revision)
    require(d["packageVersionCode"].toString()=="4"&&d["packageVersionName"]=="$generation-mcrf.performance.4")
    fun digest(file:File):String {require(file.isFile&&!Files.isSymbolicLink(file.toPath()));return MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}}
    require(digest(root.resolve("wrapper-receipt.json"))==d["wrapperReceiptSha256"]&&digest(root.resolve("native-receipt.json"))==d["nativeReceiptSha256"])
    val wrapper=groovy.json.JsonSlurper().parse(root.resolve("wrapper-receipt.json")) as Map<*,*>
    require(wrapper["kind"]=="csqtt"&&wrapper["sourceStable"]==true&&wrapper["state"]=="COMPILED_NOT_EXECUTED"&&wrapper["processGroupContract"]==1&&wrapper["turnHashPoolContract"]==1&&wrapper["captchaWaiterCapability"]=="csqtt-id48-v1")
    requireP3TurnPerformance(root.resolve("wrapper-performance"),wrapper,"csqtt",providers.gradleProperty("p3TurnPerformanceGate").orNull=="true")
    val native=groovy.json.JsonSlurper().parse(root.resolve("native-receipt.json")) as Map<*,*>
    require(native["engine"]==kind&&native["generation"]==generation&&native["revision"]==revision&&native["state"]=="COMPILED_NOT_EXECUTED"&&native["sourceStable"]==true)
    if(release08HistoricalCandidateAllowed)require(digest(file("../transports/swg/prepare-csqtt-historical.py"))==native["adapterSha256"]){"Retained historical adapter changed"}
    val abis=setOf("arm64-v8a","armeabi-v7a","x86_64")
    val rows=(d["artifacts"] as List<*>).map {it as Map<*,*>}
    val paths=abis.flatMap {abi->listOf("$abi/lib$kind.so","$abi/libcsqtt_transport.so")}.toSet()
    require(rows.size==6&&rows.map {it["path"]}.toSet()==paths)
    rows.forEach {row->
        val file=root.resolve(row["path"].toString());require(file.length()==row["bytes"].toString().toLong()&&digest(file)==row["sha256"])
        val rust=row["path"].toString().endsWith("/libcsqtt_transport.so")
        val original=((if(rust)native else wrapper)["artifacts"] as List<*>).map {it as Map<*,*>}.single {it["abi"]==row["abi"]&&(rust||it["file"].toString().replace('\\','/').endsWith("/libqwdtt.so"))}
        require(original["sha256"]==row["sha256"]&&original["bytes"].toString()==row["bytes"].toString())
    }
    require(root.resolve("licenses/CSQTT-LICENSE").isFile&&root.resolve("licenses/qwdtt-LICENSE").isFile)
    d
}
val bsGate=providers.gradleProperty("bsEngineInputs").orNull?.let{file(it)}
fun hasUnderlayMarker(binary:File,marker:String):Boolean =
    binary.isFile&&binary.readBytes().toString(Charsets.ISO_8859_1).contains(marker)
val underlayAbis=listOf("arm64-v8a","armeabi-v7a","x86_64")
val bsSocksKinds=setOf("csqtt","csqtt20","csqtt215","csqtt25","qwdtt")
fun socksMarker(kind:String)="MCRF_SOCKS_UDP_SOURCE_V1_$kind"
fun claimedSocksIngress(proof:Map<*,*>,allowed:Set<String>):Set<String> {
    val value=proof["socksUdpSource"]?:return emptySet()
    require(value is Map<*,*>&&value.entries.all {it.key in allowed&&it.value==1}) {
        "Invalid SOCKS UDP source capability map"
    }
    return allowed.filter {value[it]==1}.toSet()
}
val socksIngressOverlaySha by lazy {
    MessageDigest.getInstance("SHA-256").digest(file("../transports/socks-owner/overlay.py").readBytes())
        .joinToString(""){"%02x".format(it.toInt() and 255)}
}
fun requireSocksIngressOverlay(proof:Any?,mode:String) {
    require(proof is Map<*,*>&&proof["contract"]==1&&proof["mode"]==mode&&proof["overlaySha256"]==socksIngressOverlaySha) {
        "SOCKS ingress source overlay differs: $mode"
    }
}
fun verifySocksIngress(root:File,proof:Map<*,*>,kinds:Set<String>,library:String,rowsKey:String="artifacts") {
    if(kinds.isEmpty())return
    val rows=(proof[rowsKey] as List<*>).map {it as Map<*,*>}
    require(rows.size==underlayAbis.size&&rows.map {it["abi"]}.toSet()==underlayAbis.toSet())
    for(abi in underlayAbis){
        val row=rows.single {it["abi"]==abi}
        val relative="$abi/$library"
        val binary=root.resolve(relative)
        val recorded=row["file"]?:row["path"]
        require((recorded==null&&rowsKey=="files"||recorded?.toString()?.replace('\\','/')==relative)&&
            binary.isFile&&binary.canonicalFile==binary.absoluteFile)
        val bytes=binary.readBytes()
        require(bytes.size.toLong()==row["bytes"].toString().toLong()&&
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)}==row["sha256"]) {
            "SOCKS ingress native pin differs: $relative"
        }
        val content=bytes.toString(Charsets.ISO_8859_1)
        require(kinds.all {socksMarker(it) in content}) {
            "SOCKS ingress capability does not match native bytes: $relative"
        }
    }
}
fun standaloneSocksIngress(root:File?,proof:Map<*,*>?,kind:String,rowsKey:String="artifacts"):Boolean {
    if(root==null||proof==null)return false
    val claimed=claimedSocksIngress(proof,setOf(kind))
    val mode=when(kind){"s3bypass"->"s3";"masterdnsvpn"->"masterdns";else->kind}
    if(kind in claimed)requireSocksIngressOverlay(proof["socksUdpSourceOverlay"],mode)
    verifySocksIngress(root,proof,claimed,"lib$kind.so",rowsKey)
    return kind in claimed
}
val bsGateSha=providers.gradleProperty("bsEngineInputsSha256").orNull
val bsDescriptor=bsGate?.let{gate->
    require(providers.gradleProperty("bsEngineCandidateGate").orNull=="true"&&bsGateSha?.matches(Regex("[0-9a-f]{64}"))==true){"BS needs an explicit frozen source-bound input gate"}
    val process=ProcessBuilder("python",file("../transports/swg/bs_engine_inputs.py").absolutePath,"--gate",gate.absolutePath,"--sha256",requireNotNull(bsGateSha)).redirectErrorStream(true).start()
    val output=process.inputStream.bufferedReader().use{it.readText()}
    require(process.waitFor()==0){"BS input gate refused: $output"}
    (groovy.json.JsonSlurper().parse(gate) as Map<*,*>).also {descriptor->
        require(descriptor["schema"].toString()=="3"&&descriptor["layout"]=="rust-multicall-v1")
        require(descriptor["performanceStatus"]=="CANDIDATE_NOT_MEASURED"&&descriptor["releaseAccepted"]==false){"BS opt-z candidate has no release performance acceptance"}
    }
}
val bsStage=bsGate?.let{gate->tasks.register<StageBsEngine>("prepareBsEngine"){
    this.gate.set(gate);gateSha.set(requireNotNull(bsGateSha));verifier.set(file("../transports/swg/bs_engine_inputs.py"))
    jniDirectory.set(layout.buildDirectory.dir("generated/bs-engine/jni"));assetsDirectory.set(layout.buildDirectory.dir("generated/bs-engine/assets"))
    // The verifier rechecks external frozen sources/receipts on every use.
    outputs.upToDateWhen{false}
}}
val bsSocksIngress=bsDescriptor?.let {descriptor->
    // bs_engine_inputs.py verifies this receipt against the frozen input gate
    // and stages the exact libqwdtt bytes under the libbs.so package name.
    val input=(descriptor["inputs"] as Map<*,*>)["wrapper"] as Map<*,*>
    val receipt=file(input["path"].toString())
    val wrapper=groovy.json.JsonSlurper().parse(receipt) as Map<*,*>
    claimedSocksIngress(wrapper,bsSocksKinds).also {verifySocksIngress(receipt.parentFile,wrapper,it,"libqwdtt.so")}
}.orEmpty()
val bsRouterFeatures=bsDescriptor?.takeIf {it["nativeRoutingContract"]==1}?.let {descriptor->
    val inputs=descriptor["inputs"] as Map<*,*>
    fun proofFile(kind:String)=file((inputs[kind] as Map<*,*>)["path"].toString())
    val wrapper=proofFile("wrapper").parentFile
    val rust=groovy.json.JsonSlurper().parse(proofFile("rust")) as Map<*,*>
    val artifacts=(rust["artifacts"] as List<*>).map {it as Map<*,*>}
    fun transport(abi:String)=file(artifacts.single {it["abi"]==abi}["path"].toString())
    val router=underlayAbis.all {hasUnderlayMarker(transport(it),"MCRF_BS_ROUTER_LISTENING ")}
    val qwdtt=router&&underlayAbis.all {hasUnderlayMarker(wrapper.resolve("$it/libqwdtt.so"),"MCRF_QWDTT_UNDERLAY")}
    val legacy=router&&underlayAbis.all {hasUnderlayMarker(wrapper.resolve("$it/libqwdtt.so"),"MCRF_CSQTT_LEGACY_UNDERLAY")&&
        hasUnderlayMarker(transport(it),"MCRF_CSQTT_LEGACY_UNDERLAY")}
    val modern=router&&underlayAbis.all {hasUnderlayMarker(wrapper.resolve("$it/libqwdtt.so"),"MCRF_CSQTT_MODERN_UNDERLAY")&&
        hasUnderlayMarker(transport(it),"MCRF_CSQTT_MODERN_UNDERLAY")}
    mapOf("bsRouterContract" to router,"qwdttUnderlayContract" to qwdtt,
        "csqttLegacyUnderlayContract" to legacy,"csqttModernUnderlayContract" to modern)
}
val engineKinds=listOf("bs","csqtt","csqtt25","qwdtt","wdtt","openflux","olcrtc","dnstt","vaydns","slipstream","sstp","masterdnsvpn","warpscout","tgws","s3bypass")+historicalKinds+optionalKinds+protocolKinds+primaryKinds
val slipstreamStage=providers.gradleProperty("slipstreamStage").orNull?.let {file(it)}
val slipstreamDescriptor=slipstreamStage?.let {root->
    require(providers.gradleProperty("slipstreamNativeGate").orNull=="true"){"Slipstream requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="slipstream"&&d["repository"]=="Mygod/slipstream-rust"&&d["commit"]=="7de506b222c83ae97a19a618e33fe26899af1bd5"&&d["picoquicCommit"]=="d4a865c54929cfeb2a61902a0340b8758ad5492e")
    require(d["slipstreamContract"]==1&&d["state"]=="COMPILED_OWNED_FIXTURE_VERIFIED"&&d["sourceStable"]==true&&d["producerComplete"]==true&&d["privateUds"]==true&&d["mandatoryLeafPin"]==true)
    require(digest(root.resolve("notice-manifest.json"))==d["noticeManifestSha256"])
    require(digest(root.resolve("built-rust-package-ids.json"))==d["builtRustIdsSha256"]&&digest(root.resolve("rust-metadata.json"))==d["rustMetadataSha256"])
    require(digest(root.resolve("recovered-built-rust-package-ids.json"))==d["recoveredRustIdsSha256"]&&digest(root.resolve("legal-inventory-recovery.json"))==d["legalInventoryRecoverySha256"])
    require(digest(root.resolve("c-dependencies.json"))==d["dependencyReceiptSha256"])
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    require(digest(root.resolve("fixture-evidence.json"))==d["fixtureEvidenceSha256"])
    val evidence=groovy.json.JsonSlurper().parse(root.resolve("fixture-evidence.json")) as Map<*,*>
    require(evidence["state"]=="PASS_P3_SLIPSTREAM_OWNED_FIXTURE"&&evidence["sourceManifestSha256"]==d["sourceManifestSha256"]&&evidence["failures"]==0&&evidence["skipped"]==0)
    require(evidence["originalCServerInterop"]==true&&evidence["originalCCommit"]=="397850b16e70a52513269134b2c7b9aa13a56745")
    require(digest(root.resolve("slipstream-tests.jsonl"))==evidence["logSha256"])
    val cases=(evidence["cases"] as List<*>).map {it.toString()}
    require("TestMcrfSlipstreamOriginalCServerInterop" in cases)
    if(d["androidPhysicalSocketBinding"]==true) {
        require("TestMcrfSlipstreamOwnedWirePhysicalNetwork" in cases)
        require(d["underlayPatchSha256"]==digest(projectDir.resolve("../transports/slipstream/android-underlay.patch")))
    }
    val cfixture=d["originalCFixture"] as Map<*,*>
    require(cfixture["loopbackOnly"]==true&&digest(root.resolve("cfixture-source-manifest.json"))==cfixture["sourceManifestSha256"]&&digest(root.resolve("cfixture-source.json"))==cfixture["sourceReceiptSha256"])
    require(cases.containsAll(listOf("TestMcrfSlipstreamStrictConfigAndMandatoryLeaf","TestMcrfSlipstreamRejectDuplicateAndTrailingConfig","TestMcrfSlipstreamEndpointAndKeepAliveBounds","TestMcrfSlipstreamUnauthenticatedClientCannotOpenRemoteStream","TestMcrfSlipstreamPrivateRelayPreservesHalfClose","TestMcrfSlipstreamCancellationClosesPendingRemoteAuth","TestMcrfSlipstreamOwnedWireData","TestMcrfSlipstreamWrongLeafStopsBeforeRemoteSOCKS","TestMcrfSlipstreamParentDeathStopsCore","TestMcrfSlipstreamStdinEOFStopsCore")))
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==6)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64"))for(library in listOf("libslipstream.so","libslipstream_core.so")){
        val name="$abi/$library";val row=artifacts.single {it["file"]==name};val binary=root.resolve(name)
        require(row["abi"]==abi&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("Slipstream-LICENSE","picoquic-LICENSE","picotls-LICENSE","openssl-LICENSE","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    d
}
val vayDnsStage=providers.gradleProperty("vayDnsStage").orNull?.let {file(it)}
val vayDnsDescriptor=vayDnsStage?.let {root->
    require(providers.gradleProperty("vayDnsNativeGate").orNull=="true"){"VayDNS requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="vaydns"&&d["repository"]=="net2share/vaydns"&&d["commit"]=="a0ff70110d5e96686ab8f4c8e1c44cd09be07a75"&&d["vaydnsContract"]==1&&d["state"]=="COMPILED_NOT_EXECUTED"&&d["sourceStable"]==true&&d["producerComplete"]==true)
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    val hostFile=root.resolve("host-evidence.json");require(digest(hostFile)==d["hostEvidenceSha256"])
    val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
    require(host["state"]=="PASS_P3_VAYDNS_HOST"&&host["sourceManifestSha256"]==d["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
    require(digest(root.resolve("vaydns-host-tests.jsonl"))==host["logSha256"])
    val cases=(host["cases"] as List<*>).map {it.toString()}
    require(cases.size>=16&&cases.containsAll(listOf("TestMcrfVayCapacityQueuesAndCancels","TestMcrfVayOwnedDNSNoiseSOCKSData","TestMcrfVayLocalRejectionDoesNotOpenDNSStream","TestMcrfVayRemoteRejectionStopsWithoutRetry","TestMcrfVayStdinEOFStopsDuringLostNetwork")))
    val underlay=d["vaydnsUnderlayContract"]
    require(underlay==null||underlay==1)
    if(underlay==1){
        val prepared=groovy.json.JsonSlurper().parse(root.resolve("prepared-source.json")) as Map<*,*>
        require(prepared["manifestSha256"]==d["sourceManifestSha256"]&&prepared["vaydnsUnderlayContract"]==1&&host["vaydnsUnderlayContract"]==1)
        require(cases.containsAll(listOf("TestMcrfUnderlayAdmissionRejectsInvalidAndUnavailableNetwork","TestMcrfUnderlayFailedSocketBindBlocksDoHDoTAndUDP")))
    }
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==3)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64")){
        val row=artifacts.single {it["abi"]==abi};val binary=root.resolve("$abi/libvaydns.so")
        require(row["file"]=="$abi/libvaydns.so"&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
        if(underlay==1)require(row["underlayMarker"]=="MCRF_VAYDNS_UNDERLAY"&&
            row["underlayImports"]==listOf("android_setprocnetwork","android_setsocknetwork")&&
            hasUnderlayMarker(binary,"MCRF_VAYDNS_UNDERLAY"))
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("VayDNS-COPYING","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    d
}
val sstpStage=providers.gradleProperty("sstpStage").orNull?.let {file(it)}
val sstpDescriptor=sstpStage?.let {root->
    require(providers.gradleProperty("sstpNativeGate").orNull=="true"){"SSTP requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="sstp"&&d["repository"]=="ttrroyy/qThroneMobile"&&d["commit"]=="8463d3397b0a8522f92811f5c0698679ab8efc77"&&d["sstpContract"]==1&&d["state"]=="COMPILED_NOT_EXECUTED"&&d["sourceStable"]==true&&d["producerComplete"]==true)
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    val hostFile=root.resolve("host-evidence.json");require(digest(hostFile)==d["hostEvidenceSha256"])
    val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
    require(host["state"]=="PASS_P4_SSTP_HOST"&&host["sourceManifestSha256"]==d["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
    require(digest(root.resolve("sstp-host-tests.jsonl"))==host["logSha256"])
    val cases=(host["cases"] as List<*>).map {it.toString()}
    require(cases.containsAll(listOf("TestMcrfSstpStrictConfigAndSecureDefaults","TestMcrfSstpRejectAmbiguousConfigAndEndpoint","TestMcrfSstpTypedCertificateFailureIsPreserved","TestMcrfSstpCloseUnblocksStalledDisconnect","TestMcrfSstpCancelDuringPostTLSHTTPHandshake")))
    require("TestMcrfSstpOwnedTLSMSCHAPIPData" in cases)
    val physicalUnderlay=d["sstpUnderlayContract"]==1
    if(physicalUnderlay)require("TestMcrfSstpUnderlayBeforeDial" in cases)
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==3)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64")){
        val row=artifacts.single {it["abi"]==abi};val binary=root.resolve("$abi/libsstp.so")
        require(row["file"]=="$abi/libsstp.so"&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
        if(physicalUnderlay)require(row["androidUnderlayChecked"]==true)
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("SSTP-LICENSE","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    d
}
// Updated DNSTT is external and source-bound; absent stage retains the existing module.
val dnsttStage=providers.gradleProperty("dnsttStage").orNull?.let {file(it)}
val dnsttDescriptor=dnsttStage?.let {root->
    require(providers.gradleProperty("dnsttNativeGate").orNull=="true"){"DNSTT requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="dnstt"&&d["repository"]=="www.bamsoftware.com/git/dnstt.git"&&d["commit"]=="0c5c52a57d899c05428c116898941761a2ed83c2"&&d["dnsttContract"]==1&&d["state"]=="COMPILED_NOT_EXECUTED"&&d["sourceStable"]==true&&d["producerComplete"]==true)
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    val hostFile=root.resolve("host-evidence.json");require(digest(hostFile)==d["hostEvidenceSha256"])
    val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
    require(host["state"]=="PASS_P3_DNSTT_HOST"&&host["sourceManifestSha256"]==d["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
    require(digest(root.resolve("dnstt-host-tests.jsonl"))==host["logSha256"])
    val cases=(host["cases"] as List<*>).map {it.toString()}
    require(cases.containsAll(listOf("TestMcrfDnsttStrictPrivateConfig","TestMcrfDnsttRejectsUnsafeEndpoints","TestMcrfDnsttPreservesResolverAndRemoteCredentials","TestMcrfDnsttLocalAuthRejectsUnauthenticatedClient","TestMcrfDnsttRemoteAuthPreservesProtocolBoundary","TestMcrfDnsttDeadSessionClosesItsListener","TestMcrfDnsttSessionWatcherRetiresWithoutClosingLiveListener")))
    val physicalUnderlay=d["dnsttUnderlayContract"]==1
    if(physicalUnderlay)require(cases.containsAll(listOf("TestMcrfDnsttUnderlayRejectsInvalidHandle","TestMcrfDnsttUnderlayRejectsUnboundSocket")))
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==3)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64")){
        val row=artifacts.single {it["abi"]==abi};val binary=root.resolve("$abi/libdnstt.so")
        require(row["file"]=="$abi/libdnstt.so"&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
        if(physicalUnderlay)require(hasUnderlayMarker(binary,"MCRF_DNSTT_UNDERLAY"))
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("DNSTT-LICENSE","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    d
}
val olcrtcStage=providers.gradleProperty("olcrtcStage").orNull?.let {file(it)}
val olcrtcDescriptor=olcrtcStage?.let {root->
    require(providers.gradleProperty("olcrtcNativeGate").orNull=="true"){"OLCRTC requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="olcrtc"&&d["repository"]=="ghostlane-project/olcrtc"&&d["commit"]=="353c5eb0ea1f6f09e778c2a303ff13a3ad0998e3"&&d["olcrtcContract"]==1&&d["state"]=="COMPILED_NOT_EXECUTED"&&d["sourceStable"]==true&&d["producerComplete"]==true&&d["dionProvider"]==true)
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    val hostFile=root.resolve("host-evidence.json");require(digest(hostFile)==d["hostEvidenceSha256"])
    val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
    require(host["state"]=="PASS_P3_OLCRTC_HOST"&&host["sourceManifestSha256"]==d["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
    require(digest(root.resolve("olcrtc-host-tests.jsonl"))==host["logSha256"])
    val cases=(host["cases"] as List<*>).map {it.toString()}
    require(cases.containsAll(listOf("TestMcrfOlcStrictPrivateSchema","TestMcrfOlcTransportOptionsPreserveOriginalMapping","TestMcrfOlcDionUsesOnlyVP8AndPreservesLegacyProviders","TestMcrfOlcStopCancelsTheOwnedListener","TestMcrfOlcEOFIsCancellationWithoutReady","TestMcrfOlcStartupFailureIsNotSwallowed","TestShutdownClosesLinkAndConn","TestShutdownWaitsForTrackedGoroutines","TestMcrfOlcSocks5OfferedMethods")))
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==3)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64")){
        val row=artifacts.single {it["abi"]==abi};val binary=root.resolve("$abi/libolcrtc.so")
        require(row["file"]=="$abi/libolcrtc.so"&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("OLCRTC-LICENSE","OLCRTC-NOTICE","OLCRTC-ADAPTER-LICENSE","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    val physicalUnderlay="TestMcrfOlcPhysicalNetworkAdmission" in cases&&
        underlayAbis.all {hasUnderlayMarker(root.resolve("$it/libolcrtc.so"),"MCRF_OLCRTC_UNDERLAY")}
    val rtxPrimaryFix = "TestMcrfOlcRtxBeforePrimaryVideo" in cases
    if(rtxPrimaryFix){
        val testLog=root.resolve("olcrtc-host-tests.jsonl")
        require(testLog.useLines {lines->lines.any {
            val event=groovy.json.JsonSlurper().parseText(it) as Map<*,*>
            event["Action"]=="pass"&&event["Package"]=="github.com/openlibrecommunity/olcrtc/internal/engine/jitsi"&&event["Test"]=="TestMcrfOlcRtxBeforePrimaryVideo"
        }}){"OLCRTC release 8 requires the RTX-first test PASS event"}
    }
    Triple(d,physicalUnderlay,rtxPrimaryFix)
}
val masterDnsStage=providers.gradleProperty("masterdnsvpnStage").orNull?.let {file(it)}
val masterDnsDescriptor=masterDnsStage?.let {root->
    require(providers.gradleProperty("masterdnsvpnNativeGate").orNull=="true"){"MASTERDNS requires its own frozen external stage"}
    fun digest(input:File):String {
        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
        return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val d=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(d["kind"]=="masterdnsvpn"&&d["repository"]=="masterking32/MasterDnsVPN"&&d["commit"]=="acbf1c61f90786f41b975d2e2f616afbce292b29"&&d["masterdnsvpnContract"]==1&&d["state"]=="COMPILED_NOT_EXECUTED"&&d["sourceStable"]==true&&d["producerComplete"]==true)
    require(digest(root.resolve("source-manifest.json"))==d["sourceManifestSha256"])
    val hostFile=root.resolve("host-evidence.json");require(digest(hostFile)==d["hostEvidenceSha256"])
    val host=groovy.json.JsonSlurper().parse(hostFile) as Map<*,*>
    require(host["state"]=="PASS_P4_MASTERDNS_HOST"&&host["sourceManifestSha256"]==d["sourceManifestSha256"]&&host["failures"]==0&&host["skipped"]==0)
    require(digest(root.resolve("masterdnsvpn-host-tests.jsonl"))==host["logSha256"])
    val cases=(host["cases"] as List<*>).map {it.toString()}
    require(cases.containsAll(listOf("TestMcrfMasterStrictConfigDoesNotExposeCliPaths","TestMcrfMasterPrivateConfigForcesAuthAndNoPersistence","TestMcrfMasterRejectsAmbiguousOrUnspecifiedEncryption","TestMcrfMasterAdapterUsesTheOwnerContext","TestMcrfMasterServerCannotRaiseTheAndroidWorkerLimit","TestMcrfMasterConnectionReleasesItsSlotOnlyOnce","TestMcrfMasterOwnerCancellationClosesIdleHandshake","TestMcrfMasterOwnedEncryptedDNSAndSOCKSData","TestMcrfMasterLocalRejectionDoesNotOpenRemoteSOCKS","TestMcrfMaster512ClientsQueueInsteadOfReset")))
    val physicalUnderlay=d["masterDnsUnderlayContract"]==1
    if(physicalUnderlay)require("TestMcrfMasterUnderlayBeforeUDP" in cases)
    val artifacts=(d["artifacts"] as List<*>).map {it as Map<*,*>};require(artifacts.size==3)
    for(abi in listOf("arm64-v8a","armeabi-v7a","x86_64")){
        val row=artifacts.single {it["abi"]==abi};val binary=root.resolve("$abi/libmasterdnsvpn.so")
        require(row["file"]=="$abi/libmasterdnsvpn.so"&&row["elfChecked"]==true&&binary.length()==row["bytes"].toString().toLong()&&digest(binary)==row["sha256"])
        if(physicalUnderlay)require(row["androidUnderlayChecked"]==true)
    }
    val legal=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((legal["missingModules"] as List<*>).isEmpty()&&(legal["linkedModules"] as Number).toInt()>0)
    val notices=(legal["files"] as List<*>).map {it as Map<*,*>}
    require(notices.map {it["file"]}.containsAll(listOf("MASTERDNS-LICENSE","go/LICENSE")))
    for(row in notices){val input=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(input.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&digest(input)==row["sha256"])
    }
    d
}
val s3BypassStage=providers.gradleProperty("s3BypassStage").orNull?.let {file(it)}
val s3BypassDescriptor=s3BypassStage?.let {root->
    require(providers.gradleProperty("s3BypassCandidateGate").orNull=="true"){"S3 requires a frozen external stage"}
    val descriptor=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(descriptor["kind"]=="s3bypass"&&descriptor["state"]=="COMPILED_NOT_EXECUTED"&&descriptor["sourceStable"]==true&&descriptor["producerComplete"]==true&&descriptor["commit"]=="b54ed13e3d7473ad8c25b5c39dfe127b004db540"){"S3 native source/state mismatch"}
    val rows=(descriptor["artifacts"] as List<*>).map {it as Map<*,*>}
    require(rows.size==3)
    val underlay=descriptor["s3UnderlayContract"]
    require(underlay==null||underlay==1)
    if(underlay==1){
        fun digest(name:String)=MessageDigest.getInstance("SHA-256").digest(root.resolve(name).readBytes())
            .joinToString(""){"%02x".format(it.toInt()and 255)}
        val proof=descriptor["underlayHostTests"] as Map<*,*>
        require(proof["cases"]==listOf("TestMcrfUnderlayRejectsInvalidOrUnavailableProcessNetwork","TestMcrfS3HTTPClientRejectsUnavailableSocketBinding"))
        require(digest("s3-underlay-host-tests.log")==proof["sha256"]&&digest("source-manifest.json")==descriptor["sourceManifestSha256"])
    }
    val notices=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require((notices["missingModules"] as List<*>).isEmpty()){"S3 dependency notices require review; native compilation is not package acceptance"}
    require((notices["linkedModules"] as Number).toInt()>0)
    require((notices["files"] as List<*>).map {(it as Map<*,*>)["file"]}.containsAll(listOf("s3bypass-LICENSE","S3-Bypass-app-LICENSE","go/LICENSE")))
    (notices["files"] as List<*>).forEach {item->
        val row=item as Map<*,*>;val notice=root.resolve("licenses/"+row["file"].toString()).canonicalFile
        require(notice.path.startsWith(root.resolve("licenses").canonicalPath+File.separator)&&notice.isFile)
        require(MessageDigest.getInstance("SHA-256").digest(notice.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}==row["sha256"]){"S3 notice bytes changed"}
    }
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach {abi->
        val row=rows.single {it["abi"]==abi}
        val binary=root.resolve("$abi/libs3bypass.so")
        require(row["file"]=="$abi/libs3bypass.so"&&row["elfChecked"]==true&&binary.isFile&&binary.length()==row["bytes"].toString().toLong())
        require(MessageDigest.getInstance("SHA-256").digest(binary.readBytes()).joinToString(""){"%02x".format(it.toInt() and 255)}==row["sha256"]){"S3 native bytes changed"}
        if(underlay==1)require(row["underlayMarker"]=="MCRF_S3BYPASS_UNDERLAY"&&
            row["underlayImports"]==listOf("android_setprocnetwork","android_setsocknetwork")&&
            hasUnderlayMarker(binary,"MCRF_S3BYPASS_UNDERLAY"))
    }
    listOf("s3bypass-LICENSE","S3-Bypass-app-LICENSE").forEach {require(root.resolve("licenses/$it").isFile)}
    descriptor
}
fun moduleKind(flavor:String) = when(flavor){"tlscore"->"tls-core";"singbox"->"sing-box";else->flavor}
fun moduleLibrary(flavor:String) = if (flavor == "tlscore") "libtls_core.so" else "lib$flavor.so"
val optionalStage=providers.gradleProperty("optionalCoreStage").orNull?.let {file(it)}
val protocolsStage=providers.gradleProperty("protocolsNativeStage").orNull?.let {file(it)}
if(protocolsStage!=null){
    val root=requireNotNull(protocolsStage)
    require(providers.gradleProperty("protocolsNativeGate").orNull=="true"){"Protocol module needs the common native gate"}
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(receipt["state"]=="COMPILED_OWNED_FIXTURE_VERIFIED"&&receipt["producerComplete"]==true&&receipt["sourceStable"]==true&&
        receipt["kind"]=="protocols"&&receipt["repository"]=="Leadaxe/sing-box-lx"&&receipt["commit"]=="3d3d3db3a2ccef3b1a8eb71b831ed2461c54b94d"&&receipt["contract"].toString()=="1")
    val required=setOf("TestMcrfProtocolsStrictConfig","TestMcrfProtocolsSshHostTrust","TestMcrfProtocolsDnsNotSilentlyDropped","TestMcrfProtocolsAddressFraming",
        "TestMcrfProtocolsAnonymousAndBadPasswordRejected","TestMcrfProtocolsOwnerEofAndStop","TestMcrfProtocolsDiagnosticPrivacy",
        "TestMcrfProtocolsTuicOriginalWire","TestMcrfProtocolsAnyTlsOriginalWire","TestMcrfProtocolsNaiveCronetOriginalWire","TestMcrfProtocolsSshOriginalWire",
        "TestMcrfProtocolsUdpSourcePortPin","TestMcrfProtocolsDescriptor","TestMcrfProtocolsPhysicalNetworkBinding","TestMcrfProtocolsSystemDnsLifecycle")
    val checked=(receipt["cases"] as List<*>).map {it.toString()}.toSet()
    require(checked.containsAll(required)&&receipt["failures"].toString()=="0"&&receipt["skipped"].toString()=="0")
    fun bound(name:String,field:String){
        val input=root.resolve(name);require(input.isFile)
        val digest=MessageDigest.getInstance("SHA-256");input.inputStream().use {stream->val buffer=ByteArray(65536);while(true){val n=stream.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
        require(receipt[field]==digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}){"Protocol evidence changed: $name"}
    }
    bound("source-manifest.json","sourceManifestSha256");bound("notice-manifest.json","noticeManifestSha256");bound("owned-tests.jsonl","ownedLogSha256")
    val notices=groovy.json.JsonSlurper().parse(root.resolve("notice-manifest.json")) as Map<*,*>
    require(notices["complete"]==true&&(notices["missing"] as List<*>).isEmpty())
    val legalRoot=root.resolve("licenses").canonicalFile
    val legalFiles=(notices["files"] as List<*>).map{it as Map<*,*>};require(legalFiles.isNotEmpty())
    require(legalFiles.map{it["file"].toString()}.distinct().size==legalFiles.size&&legalRoot.walkTopDown().count{it.isFile}==legalFiles.size)
    legalFiles.forEach {row->
        val name=row["file"].toString();require(!File(name).isAbsolute&&name.split('/','\\').none{it==".."})
        val input=legalRoot.resolve(name);require(input.isFile&&input.absoluteFile.normalize()==input.canonicalFile&&!Files.isSymbolicLink(input.toPath())&&input.length()==row["bytes"].toString().toLong())
        val digest=MessageDigest.getInstance("SHA-256");input.inputStream().use{stream->val b=ByteArray(65536);while(true){val n=stream.read(b);if(n<0)break;digest.update(b,0,n)}}
        require(row["sha256"]==digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}){"Protocol packaged notice bytes changed"}
    }
    val artifacts=(receipt["artifacts"] as List<*>).map {it as Map<*,*>}
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach {abi->
        val row=artifacts.single {it["abi"]==abi&&it["file"]=="$abi/libprotocols.so"}
        val binary=root.resolve("$abi/libprotocols.so");require(binary.length()==row["bytes"].toString().toLong()&&row["elfChecked"]==true)
        val digest=MessageDigest.getInstance("SHA-256");binary.inputStream().use {stream->val buffer=ByteArray(65536);while(true){val n=stream.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
        require(row["sha256"]==digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)})
    }
}
val warpScannerStage=providers.gradleProperty("warpScannerStage").orNull?.let {file(it)}
warpScannerStage?.let {root ->
    require(providers.gradleProperty("warpScannerCandidateGate").orNull=="true") {"Warp candidate requires an explicit frozen gate"}
    val receipt=groovy.json.JsonSlurper().parse(root.resolve("receipt.json")) as Map<*,*>
    require(receipt["stage"]=="android-warp-fast-candidate" && receipt["upstream"]=="d35fa797e702cc1e930701568c184aa99459f692" && receipt["hostTestsPassed"]==true)
    require(receipt["durabilityEchoes"].toString()=="10" && receipt["candidateBudgetQuick"].toString()=="2" && receipt["candidateBudgetExtended"].toString()=="8")
    val rows=(receipt["files"] as List<*>).map {it as Map<*,*>};require(rows.size==3)
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach {abi ->
        val row=rows.single {it["abi"]==abi && it["kind"]=="warpscout"}
        val binary=root.resolve("candidates/$abi/libwarpscout.so")
        require(binary.isFile && binary.length()==row["bytes"].toString().toLong())
        val digest=MessageDigest.getInstance("SHA-256")
        binary.inputStream().use {input -> val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
        require(row["sha256"]==digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}) {"Warp candidate digest mismatch"}
    }
}
val optionalGate=providers.gradleProperty("optionalCoreNativeGate").orNull=="true"
val optionalCommits=mapOf("xray" to "e662c22ab1096883c4df200a0e8068a89da04df1","tlscore" to "ebe0747b41823e02335ad3c7ae531bc577e7bc75")
val optionalPhysicalModules=mutableSetOf<String>()
val optionalStrictIngress=mutableSetOf<String>()
if(optionalStage!=null){
    val candidateRoot=requireNotNull(optionalStage)
    require(optionalGate){"Optional modules require the coordinator native gate; no implicit promotion"}
    val receipt=groovy.json.JsonSlurper().parse(candidateRoot.resolve("receipt.json")) as Map<*,*>
    require(receipt["api"].toString()=="1")
    val descriptors=receipt["descriptors"] as Map<*,*>
    val files=receipt["files"] as List<*>
    val strictIngress=claimedSocksIngress(receipt,optionalKinds.map(::moduleKind).toSet())
    optionalKinds.forEach {flavor->
        val kind=moduleKind(flavor);val descriptor=descriptors[kind] as Map<*,*>
        val expectedIngress = if (flavor == "xray") "authenticated-loopback-socks5-tcp-udp" else "authenticated-loopback-socks5-tcp"
        require(descriptor["api"].toString()=="1"&&descriptor["kind"]==kind&&descriptor["upstream"]==optionalCommits[flavor]&&descriptor["ingress"]==expectedIngress)
        val physicalCapability="android-child-physical-network-v1"
        val physical=(descriptor["capabilities"] as? List<*>)?.contains(physicalCapability)==true
        val strict=kind in strictIngress
        if(strict){
            val token=if(kind=="xray") "udp-authenticated-source-port-v1" else "socks5-tcp-only-v1"
            require((descriptor["capabilities"] as? List<*>)?.contains(token)==true){"Optional strict ingress descriptor differs: $kind"}
            val overlays=receipt["socksUdpSourceOverlay"] as? Map<*,*>
            requireSocksIngressOverlay(overlays?.get(kind),if(kind=="tls-core") "tls" else kind)
        }
        if(physical){
            val patch=if(flavor=="xray") "xrayPhysicalDialerPatch" else "tlsPhysicalDialerPatch"
            val expected=if(flavor=="xray") "da62cb122bb5043c2c1279a20754352fd7963798bad8565af37952a2cd892078"
                else "3025e7ca01a5d0870631096eb33a345e919e96fa6ee305e2a3979ac50f1dea2b"
            require(receipt[patch]==expected){"Optional module physical dialer proof differs: $kind"}
            if(flavor=="tlscore")require(receipt["tlsHybridRetryPatch"]=="e61ec8b6648211db2d330f0fe7f61e3e9f05dab77e42ff78776d104601fc39db"){
                "TLS-core hybrid retry proof differs"
            }
        }
        listOf("arm64-v8a","armeabi-v7a","x86_64").forEach {abi->
            val entry=files.map{it as Map<*,*>}.single{it["kind"]==kind&&it["abi"]==abi}
            val binary=candidateRoot.resolve("candidates/$kind/$abi/${moduleLibrary(flavor)}")
            require(binary.isFile&&entry["bytes"].toString().toLong()==binary.length())
            val hash=MessageDigest.getInstance("SHA-256");binary.inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}}
            require(entry["sha256"]==hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}){"Optional stage SHA mismatch for $kind/$abi"}
            if(physical)require(hasUnderlayMarker(binary,physicalCapability)){"Optional module physical capability missing: $kind/$abi"}
            if(strict)require(binary.canonicalFile==binary.absoluteFile&&hasUnderlayMarker(binary,socksMarker(kind))) {
                "Optional module strict ingress marker missing: $kind/$abi"
            }
        }
        if(physical)optionalPhysicalModules.add(flavor)
        if(strict)optionalStrictIngress.add(flavor)
    }
}
val openfluxLock=groovy.json.JsonSlurper().parse(file("../transports/transport-lock.json")) as Map<*,*>
val openfluxSource=openfluxLock["openflux"] as Map<*,*>
val openfluxCandidate=providers.gradleProperty("openfluxCandidate").orNull?.let {file(it)}
val openfluxFreshProduction=providers.gradleProperty("openfluxFreshProduction").orNull?.let {file(it)}
val openfluxTeamStage=providers.gradleProperty("openfluxTeam016Stage").orNull?.let {file(it)}
val openflux0171Stage=providers.gradleProperty("openflux0171Stage").orNull?.let {require(File(it).isAbsolute){"OpenFlux stage must be an absolute path"};file(it)}
require(openfluxCandidate==null&&openfluxFreshProduction==null&&openfluxTeamStage==null){"Historical OpenFlux stages retired; use openflux0171Stage with a new source-bound receipt"}
val openfluxStrictIngress=openflux0171Stage?.let {stage->
    val proof=groovy.json.JsonSlurper().parse(stage.resolve("receipt.json")) as Map<*,*>
    standaloneSocksIngress(stage,proof,"openflux","files")
}?:false
fun verifyOpenflux0171Stage(){
    val stage=requireNotNull(openflux0171Stage){"PENDING_NATIVE_AND_APK_BUILD: build pinned OpenFlux v0.17.1 before packaging; existing native bytes are historical"}
    fun digest(input:File)=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    val proof=groovy.json.JsonSlurper().parse(stage.resolve("receipt.json")) as Map<*,*>
    require(proof["repository"]==openfluxSource["repository"]&&proof["version"]==openfluxSource["version"]&&proof["commit"]==openfluxSource["commit"])
    require(proof["state"]=="BUILT_HOST_VERIFIED_NOT_PHONE_ACCEPTED"&&proof["sourceStable"]==true&&proof["published"]==false)
    val required=setOf("main.go","main_test.go","mcrf_proxy.go","v0171/build.ps1","v0171/mcrf_scripts.go","v0171/script_update.go","v0171/script_update_cli.go","v0171/script_lock_unix.go","v0171/script_lock_windows.go","v0171/script_update_test.go","v0171/provider_state.go","v0171/bridge_test.go","v0171/scripts-lock.json","v0171/dependencies-lock.json","../transport-lock.json",
        "v0171/provider_underlay.go","v0171/provider_underlay_android.go","v0171/provider_underlay_cli.go")
    val inputs=proof["inputs"] as Map<*,*>
    val strictInputs=if(openfluxStrictIngress)setOf("../socks-owner/overlay.py","../socks-owner/worker_test.go.txt") else emptySet()
    require(inputs.keys==required+strictInputs){"Incomplete OpenFlux source closure"}
    require(proof["officialScriptUpdater"].toString()=="2"&&proof["officialScriptUpdateCli"]=="official-pinned-v1"){"Pinned official script updater proof missing"}
    inputs.forEach{(name,sha)->require(digest(file("../transports/openflux/$name"))==sha){"OpenFlux source differs: $name"}}
    require(digest(stage.resolve("source-manifest.json"))==proof["sourceManifestSha256"])
    val files=(proof["files"] as List<*>).map{it as Map<*,*>}
    require(files.size==3&&files.map{it["abi"]}.toSet()==setOf("arm64-v8a","armeabi-v7a","x86_64"))
    files.forEach{row->val binary=stage.resolve("${row["abi"]}/libopenflux.so");require(digest(binary)==row["sha256"]&&binary.length()==row["bytes"].toString().toLong()&&hasUnderlayMarker(binary,"MCRF_OPENFLUX_UNDERLAY"))}
    val tests=(proof["tests"] as List<*>).map{it as Map<*,*>}
    val expectedTests=setOf("share.jsonl","registry.jsonl","scripts.jsonl","bridge.jsonl","cli.jsonl")+
        if(openfluxStrictIngress)setOf("socks-udp-source.jsonl") else emptySet()
    require(tests.size==expectedTests.size&&tests.map{it["file"]}.toSet()==expectedTests)
    tests.forEach{row->
        val log=stage.resolve(row["file"].toString());require(digest(log)==row["sha256"])
        val events=log.readLines().filter{it.startsWith("{")}.map{groovy.json.JsonSlurper().parseText(it) as Map<*,*>}
        require(events.none{it["Action"]=="fail"}&&events.any{it["Action"]=="pass"&&it["Test"]!=null})
        if(row["file"]=="socks-udp-source.jsonl")require(events.any {
            it["Action"]=="pass"&&it["Test"]=="TestMcrfSocksUdpSourcePinAndControlEOF"
        })
        if(row["file"]=="bridge.jsonl")require(events.filter{it["Action"]=="pass"}.map{it["Test"]}.containsAll(listOf("TestMcrf0171SessionFields","TestMcrf0171OfficialPackages","TestMcrf0171HostOwnedParameters","TestMcrf0171HostAPI","TestMcrf0171PinnedScriptIdentityAndSignature","TestMcrf0171ScriptSelectionIsPinnedAndLeaseSurvivesOwner","TestMcrf0171UpdateNeverTrustsAnArbitraryLatestURL","TestMcrf0171OfficialInventoryIsOfflineAndVerified")))
    }
}
if(openfluxTeamStage!=null){
    require(openfluxCandidate==null&&openfluxFreshProduction==null)
    val proof=groovy.json.JsonSlurper().parse(openfluxTeamStage.resolve("receipt.json")) as Map<*,*>
    require(proof["state"]=="BUILT_HOST_VERIFIED_NOT_PHONE_ACCEPTED"&&proof["sourceStable"]==true&&proof["published"]==false)
    require(proof["repository"]=="OpenFluxTeam/OpenFlux"&&proof["version"]=="v0.16.0"&&proof["commit"]=="5a46f2f1f178637538542a36c7f086f26df86bcd")
    fun sha(input:File)=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    val inputs=proof["inputs"] as Map<*,*>
    require(inputs.keys==setOf("main.go","main_test.go","mcrf_proxy.go","team016/build.ps1","team016/mailru_ready.go","team016/mailru_ready_test.go","team016/bridge_test.go","team016/testserver.go","team016/session_timeout.go","team016/session_timeout_test.go","team016/session_mobile.go"))
    inputs.forEach{(name,hash)->require(sha(file("../transports/openflux/$name"))==hash){"OpenFlux016 source differs: $name"}}
    val outputs=(proof["files"] as List<*>).map{it as Map<*,*>}
    require(outputs.map{it["abi"]}.toSet()==setOf("arm64-v8a","armeabi-v7a","x86_64")&&outputs.size==3)
    outputs.forEach{row->val binary=openfluxTeamStage.resolve("${row["abi"]}/libopenflux.so");require(sha(binary)==row["sha256"]&&binary.length()==row["bytes"].toString().toLong())}
    val tests=(proof["tests"] as List<*>).map{it as Map<*,*>}
    require(tests.map{it["file"]}.toSet()==setOf("core.jsonl","registry.jsonl","mailru.jsonl","share.jsonl","bridge.jsonl","cli.jsonl")&&tests.size==6)
    tests.forEach{row->val log=openfluxTeamStage.resolve(row["file"].toString());require(sha(log)==row["sha256"]);val events=log.readLines().filter{it.startsWith("{")}.map{groovy.json.JsonSlurper().parseText(it) as Map<*,*>};require(events.none{it["Action"]=="fail"}&&events.any{it["Action"]=="pass"&&it["Test"]!=null})}
}
if(openfluxFreshProduction!=null){
    require(openfluxCandidate==null){"Production OpenFlux cannot mix candidate identity"}
    val acceptance=file(providers.gradleProperty("openfluxFreshAcceptance").get())
    val proof=groovy.json.JsonSlurper().parse(acceptance) as Map<*,*>
    require(proof["authority"]=="human-20261026-finish-openflux-phone-publish07"&&proof["state"]=="PHONE_RUNTIME_ACCEPTED")
    require(proof["commit"]=="4f9c786cdd1d9fcd0c133e2e0fec0c5a12522610"&&proof["userDataPreserved"]==true)
    val native=MessageDigest.getInstance("SHA-256").digest(openfluxFreshProduction.resolve("arm64-v8a/libopenflux.so").readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
    require(proof["arm64Sha256"]==native)
    require(listOf("encryptedHttp","anonymousRejected","wrongKeyRejected","stopDuringStartup","stopAfterReady","stdinEof","processExitAndOutputEof").all{proof[it]==true})
}
val openfluxPromotion=providers.gradleProperty("openfluxPromotionStage").orNull?.let {file(it)}
val openfluxAck=providers.gradleProperty("openfluxAckStage").orNull?.let {path->
    require(File(path).isAbsolute){"ACK stage must be an absolute frozen stage path"};file(path)
}
val openfluxProviderV1=providers.gradleProperty("openfluxProviderStage").orNull?.let{path->
    require(File(path).isAbsolute){"Provider diagnostic stage must be an absolute frozen path"};file(path)
}
val openfluxProviderV2=providers.gradleProperty("openfluxProviderV2Stage").orNull?.let{path->
    require(File(path).isAbsolute){"Provider V2 stage must be an absolute frozen path"};file(path)
}
val openfluxProviderV3=providers.gradleProperty("openfluxProviderV3Stage").orNull?.let{path->
    require(File(path).isAbsolute){"Provider V3 stage must be an absolute frozen path"};file(path)
}
require(listOf(openfluxProviderV1,openfluxProviderV2,openfluxProviderV3).count{it!=null}<=1){"Provider V1/V2/V3 stages are mutually exclusive"}
val openfluxProvider=openfluxProviderV3?:openfluxProviderV2?:openfluxProviderV1
require(openfluxProvider==null&&openfluxPromotion==null&&openfluxAck==null){"Historical OpenFlux overlays cannot be mixed with pinned v0.17.1"}
if(openfluxTeamStage!=null)require(openfluxProvider==null&&openfluxPromotion==null&&openfluxAck==null){"OpenFlux016 cannot mix historical diagnostic overlays"}
val openfluxProviderNumber=if(openfluxProviderV3!=null)3 else if(openfluxProviderV2!=null)2 else if(openfluxProviderV1!=null)1 else 0
if(openfluxProvider!=null){
    val v2=openfluxProviderV2!=null
    val v3=openfluxProviderV3!=null
    require(providers.gradleProperty(if(v3)"openfluxProviderV3Gate" else if(v2)"openfluxProviderV2Gate" else "openfluxProviderGate").orNull=="true"&&openfluxAck==null&&openfluxPromotion==null&&openfluxCandidate==null){"Provider diagnostics require explicit gate and exclusive stage"}
    val stage=requireNotNull(openfluxProvider)
    val receipt=groovy.json.JsonSlurper().parse(stage.resolve(if(v3)"provider-diagnostic-v3-candidate.json" else if(v2)"provider-diagnostic-v2-candidate.json" else "provider-diagnostic-candidate.json")) as Map<*,*>
    require(receipt["version"].toString()==openfluxProviderNumber.toString())
    require(receipt["abi"]=="arm64-v8a"&&receipt["upstream"]=="p1neappleXpress/OpenFlux")
    require(receipt["sourceVersion"]=="v0.7.3"&&receipt["sourceCommit"]=="f12e981629a18c8c01007d59ac002254c02972bb")
    require(receipt["sourceOverlay"]==(if(v3)"mcrf-provider-stage.3" else if(v2)"mcrf-provider-stage.2" else "mcrf-mailru-ack.1+mcrf-provider-stage.1"))
    if(v2||v3){
        require(receipt["basePatchSha256"]=="4764e6add52a853c0f5f9534eb2461d3bb8070b9a7a227f15848c5c840885fc6")
        require(receipt["patchSha256"]==(if(v3)"eb444448beb44382d7bb59677a107be1b19f5be3d87ae299a9c4817970a679e7" else "25ba2ab139cb0be27d5349e7be8429da14c94fa83b76c613e4e9d56786f677e5"))
        if(v3)require(receipt["v2PatchSha256"]=="25ba2ab139cb0be27d5349e7be8429da14c94fa83b76c613e4e9d56786f677e5")
    }else require(receipt["patchSha256"]=="4764e6add52a853c0f5f9534eb2461d3bb8070b9a7a227f15848c5c840885fc6")
    val cli=receipt["cli"] as Map<*,*>
    require(cli["private"]=="--mcrf-diagnostic-config-v$openfluxProviderNumber"&&cli["prefix"]=="MCRF_PROVIDER_STAGE_V$openfluxProviderNumber "&&cli["defaultDiagnostics"]==false)
    val metadata=receipt["proposedMetadata"] as Map<*,*>
    require(metadata["scriptUpdater"].toString()=="0"&&metadata["org.mcrf.engines.provider-diagnostic"].toString()==openfluxProviderNumber.toString()&&metadata["org.mcrf.engines.provider-diagnostic-cli"]=="diagnostic-config-v$openfluxProviderNumber")
    if(v2||v3){val code=if(v3)10 else 9;require(metadata["moduleVersionCode"].toString()==code.toString()&&metadata["moduleVersion"]=="0.7.3-mcrf-diagnostic.$code"&&metadata["package"]=="org.mcrf.engines.openflux.diagnostic")}
    fun checkProviderFile(relative:String,marked:Map<*,*>,expected:String,bytes:Long){
        val input=stage.resolve(relative)
        require(input.isFile&&input.length()==bytes&&marked["bytes"].toString().toLong()==bytes&&marked["sha256"]==expected)
        val digest=MessageDigest.getInstance("SHA-256")
        input.inputStream().use{stream->val b=ByteArray(65536);while(true){val n=stream.read(b);if(n<0)break;digest.update(b,0,n)}}
        require(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==expected){"Provider diagnostic artifact differs from reviewed stage"}
    }
    checkProviderFile("arm64-v8a/libopenflux.so",receipt["native"] as Map<*,*>,if(v3)"26af028a7283d9f73a17c8ae04a94ee357bbd58641b0b0f1434aceddce5f3c53" else if(v2)"759245905e7d0ffa1cc3ed237a88aac5250c8819f8650035b32767e250747fea" else "e687063d433e4e93f128a59de4af56356632cdd8da52198e6c7626aa71812518",if(v3)27439984L else if(v2)27433616L else 27428656L)
    val license=receipt["license"] as Map<*,*>;require(license["file"]=="OpenFlux-LICENSE")
    checkProviderFile("OpenFlux-LICENSE",license,"230184f60bae2feaf244f10a8bac053c8ff33a183bcc365b4d8b876d2b7f4809",35823L)
    require(stage.walkTopDown().filter{it.isFile&&it.name.endsWith(".so")}.map{it.relativeTo(stage).invariantSeparatorsPath}.toSet()==setOf("arm64-v8a/libopenflux.so")){"Provider diagnostic stage must contain ARM64 only"}
}
if(openfluxAck!=null){
    require(providers.gradleProperty("openfluxAckGate").orNull=="true"&&openfluxCandidate==null&&openfluxPromotion==null){"ACK stage requires explicit coordinator gate and cannot mix other OpenFlux stages"}
    val stage=requireNotNull(openfluxAck)
    val marker=groovy.json.JsonSlurper().parse(stage.resolve("mailru-ack-candidate.json")) as Map<*,*>
    require(marker["version"].toString()=="1"&&marker["tag"]=="v0.7.3"&&marker["commit"]=="f12e981629a18c8c01007d59ac002254c02972bb"&&marker["upstream"]=="p1neappleXpress/OpenFlux")
    require(marker["overlay"]=="mcrf-mailru-ack.1"&&marker["moduleVersionCode"].toString()=="7"&&marker["scriptUpdater"].toString()=="0"&&marker["cli"]=="--mcrf-config")
    val overlays=mapOf("mailru_ack.go" to "84df42c087241e82cb5ad8839feb4d32e8c889f73c49445f64e58ed69d1c9799","mailru_ack_test.go" to "09506a8725c6b51574bf0d73e87b12b87e151f03b1c7d9d15f8d4809c16dce5c","mailru_ack.patch" to "eb3884cc313cef53f1b4837bcd46293d4e7e3be21f185d5dd825081278e05ef2")
    require(marker["overlays"]==overlays){"ACK overlay receipt differs from reviewed source"}
    val pins=mapOf("arm64-v8a" to ("6ace759104f6b9d50986b9efe642aa885f11a071551bd1bb243751b51a10582d" to 27420048L),"armeabi-v7a" to ("9a6f1a09bfbc65c7a0d19e3db394f20aaa5543ff8dab1a132542cb42bf0bb0ec" to 26422836L),"x86_64" to ("e6bcba87b631a85ce5294070c23270069d9512dc4563430790908b97593a02ee" to 29111784L))
    val marked=marker["files"] as Map<*,*>
    require(marked.keys==pins.keys)
    pins.forEach{(abi,pin)->
        val row=marked[abi] as Map<*,*>;val binary=stage.resolve("$abi/libopenflux.so")
        require(binary.isFile&&binary.length()==pin.second&&row["bytes"].toString().toLong()==pin.second&&row["sha256"]==pin.first)
        val digest=MessageDigest.getInstance("SHA-256")
        binary.inputStream().use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)}}
        require(digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==pin.first){"ACK native differs from reviewed stage"}
    }
}
if(openfluxPromotion!=null){
    require(providers.gradleProperty("openfluxPromotionGate").orNull=="true"&&openfluxCandidate==null){"Fresh OpenFlux requires explicit coordinator gate and cannot mix candidate/promotion"}
    val stage=requireNotNull(openfluxPromotion)
    val marker=groovy.json.JsonSlurper().parse(stage.resolve("script-updater-capability.json")) as Map<*,*>
    require(marker["version"]=="v0.7.3"&&marker["commit"]=="f12e981629a18c8c01007d59ac002254c02972bb"&&marker["interface"].toString()=="1"&&marker["scriptUpdater"].toString()=="1")
    val pins=mapOf("arm64-v8a" to "3bc4d237b183b44bc50906416720fae3f46173c6394d213a029961fff790686d","armeabi-v7a" to "7ffd9ee6fd913491ca3a47961672058890c0b11f93cf4cee8fe210a448800957","x86_64" to "82e853e6b6020723d5fbd152a6700da9303a95ca3cf48921616f9631cc11f495")
    val marked=marker["sha256"] as Map<*,*>
    pins.forEach{(abi,expected)->
        val binary=stage.resolve("$abi/libopenflux.so");require(binary.isFile)
        val digest=MessageDigest.getInstance("SHA-256")
        binary.inputStream().use{input->val b=ByteArray(65536);while(true){val n=input.read(b);if(n<0)break;digest.update(b,0,n)}}
        require(marked[abi]==expected&&digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}==expected){"Fresh OpenFlux differs from reviewed immutable native stage"}
    }
}
val openfluxVersion=if(openfluxTeamStage!=null)"v0.16.0" else if(openfluxFreshProduction!=null)"v0.13.0" else if(openfluxProvider!=null||openfluxPromotion!=null||openfluxAck!=null) "v0.7.3" else if(openfluxCandidate==null)openfluxSource["version"].toString() else providers.gradleProperty("openfluxVersion").get()
val openfluxCommit=if(openfluxTeamStage!=null)"5a46f2f1f178637538542a36c7f086f26df86bcd" else if(openfluxFreshProduction!=null)"4f9c786cdd1d9fcd0c133e2e0fec0c5a12522610" else if(openfluxProvider!=null||openfluxPromotion!=null||openfluxAck!=null) "f12e981629a18c8c01007d59ac002254c02972bb" else if(openfluxCandidate==null)openfluxSource["commit"].toString() else providers.gradleProperty("openfluxCommit").get()
require(openfluxVersion.matches(Regex("v[0-9]+\\.[0-9]+\\.[0-9]+"))&&openfluxCommit.matches(Regex("[0-9a-f]{40}")))
// Fresh core has its own producer/evidence; never relabel an old candidate.
if(openfluxVersion=="v0.13.0") {
    val stage=requireNotNull(openfluxFreshProduction?:openfluxCandidate){"OpenFlux13 requires source-bound stage and runtime acceptance for production"}
    require(openfluxCommit=="4f9c786cdd1d9fcd0c133e2e0fec0c5a12522610")
    val receipt=groovy.json.JsonSlurper().parse(stage.resolve("fresh-core-candidate.json")) as Map<*,*>
    require(receipt["interface"].toString()=="1"&&receipt["upstream"]=="p1neappleXpress/OpenFlux"&&receipt["tag"]==openfluxVersion&&receipt["commit"]==openfluxCommit&&receipt["cli"]=="--mcrf-config")
    require(receipt["scriptUpdater"].toString()=="1"&&receipt["verificationUi"].toString()=="1"&&receipt["counterObservation"].toString()=="1"&&receipt["providerDiagnostic"].toString()=="0"&&receipt["sourceStable"]==true&&receipt["productionPromotion"]==false)
    fun freshDigest(source:java.io.File):String {
        require(source.isFile)
        val digest=MessageDigest.getInstance("SHA-256")
        source.inputStream().use {input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;digest.update(buffer,0,n)}}
        return digest.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val sources=receipt["sources"] as Map<*,*>
    val expectedSources=setOf("mcrf_proxy.go","main.go","main_test.go","staged-v013/bridge_review_test.go","staged-v013/captcha_ticket.go","staged-v013/own_http_ticket.go","staged-v013/own_http_ticket_review_test.go","staged-v013/captcha_owner.go","staged-v013/captcha_owner_review_test.go","staged-v013/own_http_admission.go","staged-v013/own_http_exchange.go","staged-v013/own_http_exchange_review_test.go","staged-v013/own_http_admission_review_test.go","staged-v013/captcha_ticket_review_test.go","staged-v013/script_boundary_review_test.go","staged-v013/provider_state.go","staged-v013/provider_state_review_test.go","staged-v013/verification_ipc_review_test.go","staged-v013/reply_worker_review_test.go","staged-v013/http_gateway.go","staged-v013/http_gateway_review_test.go","staged-v013/http_worker.go","staged-v013/http_worker_review_test.go","staged-v013/document_worker.go","staged-v013/document_worker_review_test.go","staged-v013/session_observation.go","staged-v013/session_observation_review_test.go","staged-v013/session_pipeline_review_test.go","staged-v013/mobile_observation.go","staged-v013/observation_finish.go","staged-v013/observation_finish_review_test.go","staged-script/script_update.go","staged-script/script_update_test.go","staged-script/script_lock_unix.go","staged-script/script_lock_windows.go","staged-v013/deep-diagnostic/recorder.go","staged-v013/deep-diagnostic/recorder_review_test.go","staged-v013/deep-diagnostic/session_owner.go","staged-v013/deep-diagnostic/session_pipeline_review_test.go","staged-v013/deep-diagnostic/raw_owner.go","staged-v013/deep-diagnostic/lower_pipeline_review_test.go","staged-v013/deep-diagnostic/mailru_ack.go","staged-v013/deep-diagnostic/mailru_ack_review_test.go","staged-v013/deep-diagnostic/session-hook-recipe.json","build.ps1")
    require(sources.keys==expectedSources)
    expectedSources.forEach{name->require(sources[name]==freshDigest(file("../transports/openflux/$name"))){"Fresh OpenFlux source receipt mismatch: $name"}}
    val files=receipt["files"] as Map<*,*>
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach{abi->
        val marked=files[abi] as Map<*,*>;val binary=stage.resolve("$abi/libopenflux.so")
        require(marked["sha256"]==freshDigest(binary)&&marked["bytes"].toString()==binary.length().toString()){"Fresh OpenFlux native receipt mismatch: $abi"}
    }
    val requiredTests=mapOf(
        "fresh-deep-recorder-host-tests.jsonl" to setOf("TestMcrfFreshDeepRecorderExactFalseAndTrueSchema","TestMcrfFreshDeepRecorderRetainedOldOwnerCannotAffectNewRun","TestMcrfFreshDeepRecorderNilAndOutOfRangeAreNoops","TestMcrfFreshDeepRecorderConcurrentMarksAndOneFinishWinner","TestMcrfFreshDeepRecorderIndependentLiveOwnersDoNotShareBits"),
        "fresh-mailru-host-tests.jsonl" to setOf("TestMcrfFreshDeepMailruTypedAuthChangesNotSubstring","TestMcrfFreshDeepMailruAckSuccessSignalsAfterFixedWrite","TestMcrfFreshDeepMailruAckFailureDoesNotSignalReady","TestMcrfFreshDeepMailruFallbackIsIdempotentNotAnAck","TestMcrfFreshDeepMailruMissingWriterOrSessionCannotInventReady","TestMcrfFreshDeepMailruLateOldSessionDoesNotReportIntoNewOwner","TestMcrfFreshDeepMailruWriteReadyRequiresExactChannel"),
        "fresh-captcha-owner-host-tests.jsonl" to setOf("TestMcrfFreshCaptchaOwnerChecksExactRawIdentity","TestMcrfFreshCaptchaOwnerNotifierCarriesOriginalInstance","TestMcrfFreshCaptchaOwnerRetiredNotifierCannotAnnounceReplacement","TestMcrfFreshCaptchaOwnerRemovedEntryCannotAnnounce","TestMcrfFreshCaptchaOwnerRejectsNilAndNonPointerIdentity","TestMcrfFreshCaptchaOwnerNotifierDoesNotHoldManagerLock","TestMcrfFreshCaptchaOwnerReloadPublishesMatchingProvider","TestMcrfFreshCaptchaOwnerReloadDropsUnsupportedProvider"),
        "fresh-own-http-host-tests.jsonl" to setOf("TestMcrfFreshOwnHTTPCapturesExactRegisteredHandler","TestMcrfFreshOwnHTTPRejectsUnsafeOrAmbiguousAddresses","TestMcrfFreshOwnHTTPRequiresLiveRegisteredServer","TestMcrfFreshOwnHTTPPortReuseDoesNotRedirectOldLease","TestMcrfFreshOwnHTTPRejectsForeignRequestOriginAndDoesNotFollowRedirect","TestMcrfFreshOwnHTTPAdmittedHandlerDoesNotHoldOwnershipLock","TestMcrfFreshOwnHTTPAwaitReturnsOnRequestCancellation","TestMcrfFreshOwnHTTPAwaitRejectsCancelledOrClosedResult","TestMcrfFreshOwnHTTPExchangePreservesPrivateBytesAndWipesResponse","TestMcrfFreshOwnHTTPExchangeRejectsRequestBudgetsAndHopHeaders","TestMcrfFreshOwnHTTPExchangeRejectsResponseOverflowAndHeaders","TestMcrfFreshOwnHTTPExchangeBusyDoesNotLaunchAnotherHandler","TestMcrfFreshOwnHTTPExchangeCloseCancelsWaitAndDiscardsLateBody","TestMcrfFreshOwnHTTPExchangeExpiredOrRetiredOwnerCannotAdmit","TestMcrfFreshOwnHTTPExchangeParentCancellationDoesNotCloseAnotherRun","TestMcrfFreshOwnHTTPExchangeHandlerPanicStaysFiniteAndReleasesSlot","TestMcrfFreshOwnHTTPExchangeHeadAndBodylessStatusDoNotExposeBody","TestHTTPServerSyncAndAsyncHandlers","TestHTTPServerClosedOnStop"),
"fresh-bridge-host-tests.jsonl" to setOf("TestMcrfFreshShareableCarriers","TestMcrfFreshSessionKeepsWireIdentity","TestMcrfFreshStreamAndAccountRestrictions","TestMcrfFreshTicketRejectsSamePageReplacement","TestMcrfFreshTicketIsSingleUseAndCancelledTicketStaysRetired","TestMcrfFreshTicketDoesNotExportOwnHtmlOrAcceptProxyReply","TestMcrfFreshTicketRejectsAfterDetachAndInvalidCookieHeader","TestMcrfFreshTicketUpstreamCancelAndDetachInvalidate","TestMcrfFreshExpiredTicketDoesNotRenewOrDeliver","TestMcrfFreshReplyFailureIsBoundToAdmittedEpoch","TestMcrfFreshReplacementDuringOldApplyDoesNotInheritFailure","TestMcrfFreshUpstreamCancelAndDetachRetireFailureStamp","TestMcrfFreshOwnInlineDataUsesCapturedStructuredCallback","TestMcrfFreshOwnDataRejectsTrailingInvalidAndOversizedJson","TestMcrfFreshOwnDataAndBrowserCookiesAreNotInterchangeable","TestMcrfFreshOwnDataRejectsReplacementExpiryAndProxy","TestMcrfFreshOwnDataFailureRetainsOnlyExactEpoch","TestMcrfFreshOwnDocumentSnapshotChunksAreBoundedAndDefensive","TestMcrfFreshOwnDocumentInvalidOffsetsAndWrongTicketReturnNothing","TestMcrfFreshOwnDocumentRetiresWithReplacementExpiryAndReply","TestMcrfFreshOwnDocumentMaximumAndInvalidUtf8AreRejectedBeforeExport","TestMcrfFreshOwnDocumentNeverServesExternalOrProxiedPage","TestMcrfFreshTicketOwnerRetirementRejectsReplyBeforeCallback","TestMcrfFreshTicketOwnerRetirementCannotStampNewFailure","TestMcrfFreshOwnHTTPAddressNeedsCapturedScriptServerProof","TestMcrfFreshOwnHTTPAddressNeverCapturesExternalInlineOrProxy","TestMcrfFreshTicketOwnerRetiredDuringApplyCannotPoisonReplacement","TestMcrfFreshOwnHTTPManualPermitIsSingleAndKeepsOriginalDeadline","TestMcrfFreshOwnHTTPFailedAdmissionCannotRetrySameTicket","TestMcrfFreshOwnHTTPWrongPermitCannotReadReplyOrClose","TestMcrfFreshOwnHTTPReplyRequiresInitialResponseAndSeparateContract","TestMcrfFreshOwnHTTPReplyUsesCapturedApplyAndClosesExactRun","TestMcrfFreshOwnHTTPUpstreamCancelAndDetachSignalRunCloseOnce","TestMcrfFreshOwnHTTPLateResponseAfterRetirementIsWiped","TestMcrfFreshOwnHTTPCloseRetainedOwnerAfterServerLossDoesNotTouchReplacement"),
"fresh-script-host-tests.jsonl" to setOf("TestMcrfFreshCancelledRecoveryDoesNotPromotePrevious","TestMcrfFreshCancelledRollbackDoesNotSwapFiles","TestMcrfFreshCurrentRecoveryChecksExpectedWire","TestMcrfFreshNoPendingPageIsNotFailure","TestMcrfFreshOwnPageIsNotPassedToVkBrowser","TestMcrfFreshExternalCaptchaEmitsOnlyFiniteCode","TestMcrfFreshReplyCommandKeepsExactTicketAndCookieValue","TestMcrfFreshReplyCommandRejectsInvalidIdsAndUnknownMessages","TestMcrfFreshReplyCommandBoundsCookieBytesAndControls","TestMcrfFreshCancelCommandIsExactAndContainsNoCookie","TestMcrfFreshUiCommandsAreDisabledWithoutHostOptIn","TestMcrfFreshObservationEmitsOnlyAfterStopReturns","TestMcrfFreshObservationDoesNotEmitIfStopFailsToReturn","TestMcrfFreshRepliesAreSerializedWithOneBoundedNextSlot","TestMcrfFreshObsoleteReplyEmitsNoFalseSuccessOrFailureAck","TestMcrfFreshDrainedWorkerAcceptsLaterReplyWithoutOrphanSlot","TestMcrfFreshStoppedWorkerDiscardsQueuedReplyAndLateResult","TestMcrfFreshClosedQueueRejectsNewRepliesAndCancellation","TestMcrfFreshDocumentSingleReadStreamsMaximumInBoundedFrames","TestMcrfFreshDocumentReadRequiresSeparateHostGateAndExactCommand","TestMcrfFreshDocumentBlockedOutputDoesNotBlockStopOrStartMoreWorkers","TestMcrfFreshDocumentReplacementRetiresStreamBeforeEndAndDoesNotPoisonNewTicket","TestMcrfFreshDocumentShortChunkAndOutputFailureStayFiniteAndExact","TestMcrfFreshDocumentMissingOrMalformedMetadataEmitsNothing","TestMcrfFreshOwnReplyUtf8UsesSeparateCapturedApplyWorker","TestMcrfFreshOwnReplyCommandRejectsMalformedEncodingButDoesNotWidenCookies","TestMcrfFreshHTTPWireRequestTypedOwnedAndRedacted","TestMcrfFreshHTTPWireRequestRejectsShapeTypesEncodingAndIdentity","TestMcrfFreshHTTPWireRequestHeaderBodyAndDepthLimits","TestMcrfFreshHTTPWireUnicodeRejectsLoneSurrogatesAndMalformedUTF8","TestMcrfFreshHTTPWireResponseFramesBoundIdentityAndCanonicalBody","TestMcrfFreshHTTPWireResponseRejectsInvalidHeadersStatusAndBody","TestMcrfFreshHTTPWireResponseRetirementAndWriteFailureStopFrames","TestMcrfFreshHTTPWorkerSingleSlotAcrossTicketsAndCancelledHandler","TestMcrfFreshHTTPWorkerStopDoesNotWaitForBlockedOutput","TestMcrfFreshHTTPWorkerRetiredOwnerNeverInvokesExchange","TestMcrfFreshHTTPGatewayRequiresSeparateOptInAndStrictControlShape","TestMcrfFreshHTTPGatewayOpenReturnsPrivatePermitAndExactRequestIdentity","TestMcrfFreshHTTPGatewayFailedOpenHasOnlyFiniteResult","TestMcrfFreshHTTPGatewayStopDuringOpenClosesLatePermitWithoutEmission","TestMcrfFreshHTTPGatewayStaleCloseCannotRetireReplacement","TestMcrfFreshHTTPGatewayReplyPayloadAndResultRemainScopedAndRedacted","TestMcrfFreshHTTPGatewayStopRetainsBusyReplyAndDiscardsLateResult","TestMcrfFreshHTTPGatewayFailedOpenedWriteRetiresExactNativePermit","TestMcrfFreshHTTPWorkerOneQueuedTaskWaitsForActualActiveReturn","TestMcrfFreshHTTPWorkerStopWipesQueuedRequestWithoutClaimingActiveExit","TestMcrfFreshHTTPWorkerCancelOldQueuedScopeDoesNotCancelNewActiveScope","TestMcrfFreshHTTPWorkerCancelledOldActiveRetainsNewQueuedTaskUntilExit","TestMcrfFreshHTTPGatewayFollowingCommandDuringLastFrameUsesOneQueuedSlot","TestMcrfFreshHTTPGatewayQueuedOpenIsDroppedOnStopWithBoundedOverflow","TestMcrfFreshHTTPGatewayGenericOldTicketCancelPreservesQueuedReplacement"),
        "fresh-observation-host-tests.jsonl" to setOf("TestMcrfFreshMissingSessionDoesNotInventObservations","TestMcrfFreshObservationUsesCountersWithoutProviderNamesOrPayload","TestMcrfFreshObservationSnapshotsDoNotShareMutableState","TestMcrfFreshActualSessionPipeline","TestMcrfFreshActualSessionPipeline/short_O","TestMcrfFreshActualSessionPipeline/same_crypto_role","TestMcrfFreshActualSessionPipeline/wrong_crypto_key","TestMcrfFreshActualSessionPipeline/plaintext_not_batch","TestMcrfFreshActualSessionPipeline/invalid_envelope","TestMcrfFreshActualSessionPipeline/same_envelope_role","TestMcrfFreshActualSessionPipeline/valid_hello","TestMcrfFreshActualSessionPipeline/invalid_hello","TestMcrfFreshActualSessionPipeline/callback_missing","TestMcrfFreshActualSessionPipeline/replay","TestMcrfFreshDeepRawOwnerBindsOnceAndRejectsReuse","TestMcrfFreshDeepDemuxMissingCallbacksAndEmptyAreSeparate","TestMcrfFreshDeepCodecEmptyUnknownMalformedAndMissingCallback","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto","TestMcrfFreshDeepSessionActualPipeline","TestMcrfFreshDeepSessionOwnerRequiredAndNewLinksCaptureTheirSession","TestMcrfFreshDeepSessionActualPipeline/short_O","TestMcrfFreshDeepSessionActualPipeline/same_crypto_role","TestMcrfFreshDeepSessionActualPipeline/wrong_crypto_key","TestMcrfFreshDeepSessionActualPipeline/plaintext_not_batch","TestMcrfFreshDeepSessionActualPipeline/invalid_envelope","TestMcrfFreshDeepSessionActualPipeline/same_envelope_role","TestMcrfFreshDeepSessionActualPipeline/valid_hello","TestMcrfFreshDeepSessionActualPipeline/invalid_hello","TestMcrfFreshDeepSessionActualPipeline/callback_missing","TestMcrfFreshDeepSessionActualPipeline/replay","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/valid_ipv4","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/not_ipv4","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/short","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/same_role","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/wrong_key","TestMcrfFreshDeepClassicActualPipelineDoesNotMarkSessionCrypto/replay"))
    require((receipt["tests"] as List<*>).toSet()==requiredTests.keys)
    requiredTests.forEach{(name,required)->
        val log=stage.resolve(name);require(log.isFile&&log.length() in 1..(4L shl 20))
        val events=log.readLines(Charsets.UTF_8).filter{it.isNotBlank()}.map{groovy.json.JsonSlurper().parseText(it) as Map<*,*>}
        require(events.none{it["Action"]=="fail"}&&events.any{it["Action"]=="pass"&&it["Test"]==null})
        require(events.filter{it["Action"]=="pass"}.mapNotNull{it["Test"] as? String}.toSet().containsAll(required)){"Fresh OpenFlux host evidence incomplete: $name"}
    }
}
val openfluxScriptUpdater=(openfluxFreshProduction?:openfluxCandidate)?.resolve("script-updater-capability.json")?.takeIf{it.isFile}?.let {marker->
    val candidateDirectory=requireNotNull(openfluxFreshProduction?:openfluxCandidate)
    val data=groovy.json.JsonSlurper().parse(marker) as Map<*,*>
    require(data["interface"].toString()=="1"&&data["scriptUpdater"].toString()=="1"&&data["version"]==openfluxVersion&&data["commit"]==openfluxCommit)
    val digests=data["sha256"] as Map<*,*>
    listOf("arm64-v8a","armeabi-v7a","x86_64").forEach {abi->
        val hash=MessageDigest.getInstance("SHA-256");candidateDirectory.resolve("$abi/libopenflux.so").inputStream().use{input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}}
        require(digests[abi]==hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}){"Script capability binary digest mismatch for $abi"}
    };1
}?:0
if(openfluxVersion=="v0.13.0")require(openfluxScriptUpdater==1){"Fresh source-bound signed-script capability missing"}
val engineStages=engineKinds.filter{it !in primaryKinds&&it!="bs"}.associateWith {kind->tasks.register<StageEngineJni>("prepare${kind.replaceFirstChar{it.uppercase()}}Jni"){
    inputDirectory.set(swgStages[kind]?:if(kind=="s3bypass"&&s3BypassStage!=null)s3BypassStage else if(kind=="csqtt"&&csqttLegacyStage!=null)csqttLegacyStage else if(kind=="csqtt25"&&csqtt25Stage!=null)csqtt25Stage else if(kind=="tgws")telegramNative else if(kind=="warpscout"&&warpScannerStage!=null)warpScannerStage.resolve("candidates") else if(kind in optionalKinds&&optionalStage!=null)optionalStage.resolve("candidates/${moduleKind(kind)}")else if(kind=="openflux"&&(openfluxProvider!=null||openfluxAck!=null||openfluxPromotion!=null||openfluxCandidate!=null))requireNotNull(openfluxProvider?:openfluxAck?:openfluxPromotion?:openfluxCandidate) else file("src/main/jniLibs"));outputDirectory.set(layout.buildDirectory.dir("generated/engine-jni/$kind"))
    if(kind in historicalStages)inputDirectory.set(historicalStages.getValue(kind))
    if(kind=="openflux"&&openfluxFreshProduction!=null)inputDirectory.set(openfluxFreshProduction)
    if(kind=="openflux"&&openfluxTeamStage!=null)inputDirectory.set(openfluxTeamStage)
    if(kind=="openflux"){
        inputDirectory.set(openflux0171Stage?:file("../transports/openflux/v0171/pending-native"))
        doFirst{verifyOpenflux0171Stage()}
    }
    if(kind=="vaydns"&&vayDnsStage!=null)inputDirectory.set(vayDnsStage)
    if(kind=="protocols"&&protocolsStage!=null)inputDirectory.set(protocolsStage)
    if(kind=="sstp"&&sstpStage!=null)inputDirectory.set(sstpStage)
    if(kind=="dnstt"&&dnsttStage!=null)inputDirectory.set(dnsttStage)
    if(kind=="olcrtc"&&olcrtcStage!=null)inputDirectory.set(olcrtcStage)
    if(kind=="masterdnsvpn"&&masterDnsStage!=null)inputDirectory.set(masterDnsStage)
    if(kind=="slipstream"&&slipstreamStage!=null)inputDirectory.set(slipstreamStage)
    if(kind=="csqtt25"&&csqtt25VersionsStage!=null)additionalDirectory.set(csqtt25VersionsStage)
    libraries.set(if(kind=="csqtt")listOf("libqwdtt.so","libcsqtt_transport.so")else if(kind in historicalKinds)listOf("lib$kind.so","libcsqtt_transport.so")else if(kind=="csqtt25")csqtt25Libraries else if(kind=="slipstream")listOf("libslipstream.so","libslipstream_core.so")else listOf(moduleLibrary(kind)))
}}
val csqtt25Notices=csqtt25Stage?.let{stage->tasks.register<StageEngineCsqtt25Notices>("prepareCsqtt25Notices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/csqtt25-assets"))
    csqtt25VersionsStage?.let{additionalDirectory.set(it.resolve("licenses"))}
}}
val csqttLegacyNotices=csqttLegacyStage?.let{stage->tasks.register<StageEngineCsqtt25Notices>("prepareCsqttLegacyNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/csqtt-legacy-assets"))
}}
val historicalNotices=historicalStages.mapValues {(kind,stage)->tasks.register<StageEngineCsqtt25Notices>("prepare${kind.replaceFirstChar {it.uppercase()}}Notices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/$kind-assets"))
}}
val swgNotices=swgStages.mapValues{(kind,stage)->tasks.register<StageEngineSwgNotices>("prepare${kind.replaceFirstChar{it.uppercase()}}Notices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/$kind-assets"))
}}
val captchaMergedAssets=mutableMapOf<String,org.gradle.api.provider.Provider<org.gradle.api.file.Directory>>()
val s3Notices=s3BypassStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareS3BypassNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/s3bypass-assets"))
}}
val vayDnsNotices=vayDnsStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareVayDnsNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/vaydns-assets"))
}}
val slipstreamNotices=slipstreamStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareSlipstreamNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/slipstream-assets"))
}}
val sstpNotices=sstpStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareSstpNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/sstp-assets"))
}}
val dnsttNotices=dnsttStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareDnsttNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/dnstt-assets"))
}}
val olcrtcNotices=olcrtcStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareOlcrtcNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/olcrtc-assets"))
}}
val masterDnsNotices=masterDnsStage?.let {stage->tasks.register<StageEngineS3Notices>("prepareMasterDnsNotices"){
    inputDirectory.set(stage.resolve("licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/masterdnsvpn-assets"))
}}
val telegramNotices=tasks.register<StageEngineTelegramNotices>("prepareTgwsNotices"){
    inputDirectory.set(file("../app/src/main/assets/licenses"));outputDirectory.set(layout.buildDirectory.dir("generated/tgws-assets"))
}
val providerNotices=openfluxProvider?.let{stage->tasks.register<StageEngineProviderNotices>("prepareOpenfluxProviderNotices"){
    inputDirectory.set(stage);outputDirectory.set(layout.buildDirectory.dir("generated/provider-diagnostic-assets"))
}}
android {
    namespace = "org.mcrf.engines"
    // This module contains only manifests, assets and native libraries. Keeping
    // built-in Kotlin enabled would add kotlin-stdlib and a redundant classes.dex
    // to every engine APK even though there are no Kotlin sources here.
    enableKotlin = false
    compileSdk = 34
    buildFeatures { resValues = true }
    defaultConfig { applicationId = "org.mcrf.engines"; minSdk = 29; targetSdk = 34; versionCode = 4; versionName = "0.1.0-dev.4";manifestPlaceholders["csqttProcessGroupContract"]=0;manifestPlaceholders["wdttProviderOptionsContract"]=0;manifestPlaceholders["csqtt25PanelContract"]=0;manifestPlaceholders["csqttAccountOptionsContract"]=0;manifestPlaceholders["csqtt25VersionsContract"]=0 }
    flavorDimensions += "engine"
    defaultConfig {manifestPlaceholders["qwdttFingerprintContract"]=0;manifestPlaceholders["wdttMasqueContract"]=0;manifestPlaceholders["turnHashPoolContract"]=0;manifestPlaceholders["wdttDualFamilyContract"]=0;manifestPlaceholders["csqtt25SrtpModeContract"]=0;manifestPlaceholders["csqttDirectTunFdContract"]=0;manifestPlaceholders["bsRoutingSessionContract"]=0;manifestPlaceholders["bsRoutingGenerations"]="";manifestPlaceholders["csqttGoobyBuiltinContract"]=0}
    defaultConfig {
        manifestPlaceholders["bsLiveTcpContract"]=0
        listOf("bsRouterContract","qwdttUnderlayContract","csqttLegacyUnderlayContract","csqttModernUnderlayContract","wdttUnderlayContract",
            "openfluxUnderlayContract","olcrtcUnderlayContract").forEach {manifestPlaceholders[it]=0}
        manifestPlaceholders["workerSocksUdpSource"]=0
        // Legacy packaged OLCRTC keeps its original identity. Frozen providers
        // override both fields from the source-bound descriptor, including v8/v9.
        manifestPlaceholders["olcrtcSourceRepository"]="openlibrecommunity/olcrtc"
        manifestPlaceholders["olcrtcSourceCommit"]="f3ad8fb7c0d0fa981423f83269526fa94077c23d"
        bsSocksKinds.forEach {manifestPlaceholders["bsSocksUdpSource_$it"]=0}
    }
    productFlavors {
        engineKinds.forEach {kind->create(kind){dimension="engine";applicationId="org.mcrf.engines.$kind";manifestPlaceholders["engineKind"]=moduleKind(kind);manifestPlaceholders["engineLabel"]="MCRF · ${moduleKind(kind).uppercase()}"
            if(kind=="bs"){
                versionCode=bsDescriptor?.get("versionCode")?.toString()?.toInt()?:1;versionName="2.0-bs.$versionCode"
                manifestPlaceholders["engineLabel"]="MCRF · BS Engine"
                // Source-bound verifier checks the freshly compiled Go wrapper and
                // its focused host tests. Old/relabelled native stages remain zero.
                manifestPlaceholders["csqtt25SrtpModeContract"]=if(bsDescriptor?.get("csqtt25SrtpModeContract")==1)1 else 0
                manifestPlaceholders["csqttGoobyBuiltinContract"]=if(bsDescriptor?.get("csqttGoobyBuiltinContract")==1)1 else 0
                // Descriptor is admitted above by the strict all-ABI + actual Unix FD proof gate.
                manifestPlaceholders["csqttDirectTunFdContract"]=bsDescriptor?.get("directTunFdContract")?.toString()?.toInt()?:0
                manifestPlaceholders["bsRoutingSessionContract"]=if(bsDescriptor?.get("nativeRoutingContract")==1)1 else 0
                // bs_engine_inputs validates the opt-in frozen source + host proof.
                // Runtime APK acceptance remains a separate post-device gate.
                manifestPlaceholders["bsLiveTcpContract"]=if(bsDescriptor?.get("liveTcpContract")==1)1 else 0
                bsRouterFeatures.orEmpty().forEach { (feature,available)->manifestPlaceholders[feature]=if(available)1 else 0 }
                manifestPlaceholders["bsRoutingGenerations"]=if(bsDescriptor?.get("nativeRoutingContract")==1)"2.5.1,2.5.2,2.5.3" else ""
                manifestPlaceholders["originalPacketContract"]=if(bsDescriptor?.get("originalPacketContract")==1)1 else 0
                bsSocksIngress.forEach {manifestPlaceholders["bsSocksUdpSource_$it"]=1}
                listOf("csqttProcessGroupContract","csqtt25PanelContract","csqttAccountOptionsContract","csqtt25VersionsContract",
                    "qwdttFingerprintContract","turnHashPoolContract").forEach{manifestPlaceholders[it]=1}
            }
            if(kind=="s3bypass"){
                val underlay=s3BypassDescriptor?.get("s3UnderlayContract")==1
                val strictIngress=standaloneSocksIngress(s3BypassStage,s3BypassDescriptor,kind)
                versionCode=if(strictIngress)3 else if(underlay)2 else 1
                versionName="0.1.0-s3bypass.$versionCode"
                manifestPlaceholders["s3UnderlayContract"]=if(underlay)1 else 0
                if(strictIngress)manifestPlaceholders["workerSocksUdpSource"]=1
            }
            if(kind=="vaydns"&&vayDnsDescriptor!=null){
                versionCode=vayDnsDescriptor["packageVersionCode"].toString().toInt()
                versionName=vayDnsDescriptor["packageVersionName"].toString()
                manifestPlaceholders["engineLabel"]="MCRF · VayDNS"
                manifestPlaceholders["vaydnsUnderlayContract"]=if(vayDnsDescriptor["vaydnsUnderlayContract"]==1)1 else 0
            }
            if(kind=="sstp"&&sstpDescriptor!=null){versionCode=sstpDescriptor["packageVersionCode"].toString().toInt();versionName=sstpDescriptor["packageVersionName"].toString();manifestPlaceholders["engineLabel"]="MCRF · SSTP";manifestPlaceholders["sstpUnderlayContract"]=if(sstpDescriptor["sstpUnderlayContract"]==1)1 else 0}
            if(kind=="dnstt"&&dnsttDescriptor!=null){
                versionCode=dnsttDescriptor["packageVersionCode"].toString().toInt()
                versionName=dnsttDescriptor["packageVersionName"].toString()
                manifestPlaceholders["engineLabel"]="MCRF · DNSTT"
                manifestPlaceholders["dnsttUnderlayContract"]=if(dnsttDescriptor["dnsttUnderlayContract"]==1)1 else 0
            }
            if(kind=="olcrtc"&&olcrtcDescriptor!=null){
                val (receipt,physicalUnderlay,rtxPrimaryFix)=olcrtcDescriptor
                manifestPlaceholders["olcrtcSourceRepository"]=receipt["repository"].toString()
                manifestPlaceholders["olcrtcSourceCommit"]=receipt["commit"].toString()
                versionCode=receipt["packageVersionCode"].toString().toInt();versionName=receipt["packageVersionName"].toString()
                manifestPlaceholders["engineLabel"]="MCRF · OLC"
                if(physicalUnderlay){
                    manifestPlaceholders["olcrtcUnderlayContract"]=1
                    versionCode=if(rtxPrimaryFix)9 else 8;versionName="olcrtc-ghostlane-mcrf.$versionCode"
                }
            }
            if(kind=="masterdnsvpn"&&masterDnsDescriptor!=null){versionCode=masterDnsDescriptor["packageVersionCode"].toString().toInt();versionName=masterDnsDescriptor["packageVersionName"].toString();manifestPlaceholders["engineLabel"]="MCRF · MasterDnsVPN";manifestPlaceholders["masterDnsUnderlayContract"]=if(masterDnsDescriptor["masterDnsUnderlayContract"]==1)1 else 0}
            if(kind=="masterdnsvpn"&&standaloneSocksIngress(masterDnsStage,masterDnsDescriptor,kind))manifestPlaceholders["workerSocksUdpSource"]=1
            if(kind=="slipstream"&&slipstreamDescriptor!=null){
                val physicalUnderlay=slipstreamDescriptor["androidPhysicalSocketBinding"]==true
                versionCode=slipstreamDescriptor["packageVersionCode"].toString().toInt()+(if(physicalUnderlay) 1 else 0)
                versionName=if(physicalUnderlay) "slipstream-0.1.1-mcrf.2" else slipstreamDescriptor["packageVersionName"].toString()
                manifestPlaceholders["engineLabel"]="MCRF · Slipstream"
                manifestPlaceholders["slipstreamUnderlayContract"]=if(physicalUnderlay) 1 else 0
            }
            if(kind=="warpscout"&&warpScannerStage!=null){versionCode=5;versionName="1.3.1-mcrf-fast.5"}
            if(kind=="csqtt25"){versionCode=1;versionName="2.5.0-mcrf-candidate.1";manifestPlaceholders["engineLabel"]="MCRF · CSQTT 2.5"}
            if(kind in historicalKinds){
                val generation = if (kind == "csqtt20") "2.0" else "2.1.5"
                val code=if(p3p4HistoricalCandidateAllowed){
                    val descriptor=requireNotNull(historicalDescriptors[kind]);require(descriptor["packageVersionCode"].toString()=="4");4
                }else if(historicalReleaseAllowed)2 else 1
                versionCode=code;versionName="$generation-mcrf.$code";manifestPlaceholders["engineLabel"]="MCRF · CSQTT $generation"
                historicalDescriptors[kind]?.get("packageVersionCode")?.let {code->
                    require(code.toString().toInt()==4);versionCode=4;versionName="$generation-mcrf.performance.4"
                }
                resValue("string","mcrf_csqtt_generation",generation)
                resValue("string","mcrf_csqtt_revision",if (kind == "csqtt20") "2ff8a1a4fbe031fb76b799e172dce25cfe1ca942" else "de7afc23cec7481f98845bf24fc8943af19b4cf8")
                if(kind in historicalDescriptors){manifestPlaceholders["csqttProcessGroupContract"]=1;manifestPlaceholders["turnHashPoolContract"]=1}
            }
            if(kind=="csqtt"&&csqttLegacyStage!=null){versionCode=5;versionName="2.1.9-mcrf-captcha.5"}
            if(kind in swgStages){versionCode=5;versionName="0.1.0-captcha.5"}
            val packageStage=when(kind){"csqtt"->csqttLegacyStage;"csqtt25"->csqtt25Stage;in optionalKinds->optionalStage;else->swgStages[kind]}
            if(packageStage!=null){
                val descriptor=groovy.json.JsonSlurper().parse(packageStage.resolve("receipt.json")) as Map<*,*>
                if(kind in swgStages&&standaloneSocksIngress(packageStage,descriptor,kind))manifestPlaceholders["workerSocksUdpSource"]=1
                if(descriptor["turnHashPoolContract"]==1){
                    val expected=when(kind){
                        "qwdtt"->setOf("bridge_config.go")
                        "csqtt"->setOf("csqtt_bridge.go","internal/csqtt/config.go")
                        "csqtt25"->setOf("csqtt_bridge.go","internal/csqtt/config.go","internal/csqtt25/profile.go")
                        "wdtt"->setOf("mcrf_wdtt.go","socks5_server.go","http_connect_server.go")
                        else->error("Unexpected TURN feature producer")
                    }
                    val rows=(descriptor["turnFeatureInputs"] as List<*>).map {it as Map<*,*>}
                    require(rows.size==expected.size&&rows.map {it["file"]}.toSet()==expected)
                    val manifest=(groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>).map {it as Map<*,*>}
                    rows.forEach {row->
                        val name=row["file"] as String
                        val input=packageStage.resolve("turn-feature-inputs/$name")
                        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
                        val digest=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(digest==row["sha256"]&&manifest.single {it["path"].toString().replace('\\','/')==name}["sha256"]==digest)
                    }
                    manifestPlaceholders["turnHashPoolContract"]=1
                    if(kind=="wdtt"&&descriptor["wdttDualFamilyContract"]==1)manifestPlaceholders["wdttDualFamilyContract"]=1
                    if(kind=="wdtt"&&descriptor["p3PerformanceAuthority"]!=null){
                        val host=groovy.json.JsonSlurper().parse(packageStage.resolve("turn-performance-host-evidence.json")) as Map<*,*>
                        if("TestMcrfWdttRejectsPrivateConfigBeforeDNS" in (host["cases"] as List<*>)&&
                            underlayAbis.all {hasUnderlayMarker(packageStage.resolve("$it/libwdtt.so"),"MCRF_WDTT_UNDERLAY")})
                            manifestPlaceholders["wdttUnderlayContract"]=1
                    }
                    if(kind=="wdtt"&&descriptor["affectedLogSha256"]!=null){
                        val required=setOf("TestMcrfWdttRejectsPrivateConfigBeforeDNS", "TestMcrfWdttPrivateAndroidNeverFallsBackToUntaggedProof")
                        val cases=(descriptor["affectedCases"] as List<*>).toSet()
                        if(cases.containsAll(required)){
                            val log=packageStage.resolve("expansion-affected-tests.jsonl")
                            require(log.isFile&&!Files.isSymbolicLink(log.toPath()))
                            val digest=MessageDigest.getInstance("SHA-256").digest(log.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                            require(digest==descriptor["affectedLogSha256"])
                            val events=log.readLines().filter {it.isNotBlank()}.map {groovy.json.JsonSlurper().parseText(it) as Map<*,*>}
                            require(required.all {name->events.count {it["Test"]==name&&it["Action"]=="pass"}==1}&&
                                events.none {it["Action"] in setOf("fail","skip")})
                            if(underlayAbis.all {hasUnderlayMarker(packageStage.resolve("$it/libwdtt.so"),"MCRF_WDTT_UNDERLAY")})
                                manifestPlaceholders["wdttUnderlayContract"]=1
                        }
                    }
                }
                providers.gradleProperty("p2ExpansionSourceReadySha256").orNull?.let {readySha->
                    val origin=groovy.json.JsonSlurper().parse(packageStage.resolve("prepared-expansion-source.json")) as Map<*,*>
                    require(descriptor["expansionAuthority"]=="human-20261021-expanded-p2-whole-source-before-common-verification"&&origin["sourceReadySha256"]==readySha&&origin["kind"]==kind)
                    val compiled=groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>
                    fun sourceRows(rows:List<*>)=rows.map {it as Map<*,*>}.map {it["path"].toString().replace('\\','/')+"="+it["sha256"]}.sorted()
                    require(sourceRows(compiled)==sourceRows(origin["inputs"] as List<*>)){"Retained native input set differs from current frozen source"}
                }
                if(kind=="qwdtt"&&descriptor["fingerprintContract"]==1){
                    val expected=setOf("mcrf_qwdtt_fingerprint.go","bridge_config.go","creds.go","creds_vkcalls.go","profiles.go","captcha_v2.go","main.go")
                    val rows=(descriptor["fingerprintInputs"] as List<*>).map {it as Map<*,*>}
                    require(rows.size==expected.size&&rows.map {it["file"]}.toSet()==expected)
                    val manifest=(groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>).map {it as Map<*,*>}
                    rows.forEach {row->
                        val name=row["file"] as String
                        val input=packageStage.resolve("fingerprint-inputs/$name")
                        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
                        val sha=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(sha==row["sha256"]&&manifest.single {it["path"].toString().replace('\\','/')==name}["sha256"]==sha)
                    }
                    manifestPlaceholders["qwdttFingerprintContract"]=1
                }
                if(kind=="csqtt"&&descriptor["accountOptionsContract"]==1){
                    val archive=packageStage.resolve("account-options-inputs")
                    val adapter=archive.resolve("prepare_csqtt.py")
                    require(adapter.isFile&&!Files.isSymbolicLink(adapter.toPath()))
                    val sha=MessageDigest.getInstance("SHA-256").digest(adapter.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                    require(sha==descriptor["accountAdapterSha256"]&&sha=="27ca4d970f34cedd8f44e6cf0a8dbbcc51010ee24a33f238a2850688371dbd00")
                    val rows=(descriptor["accountBridgeInputs"] as List<*>).map {it as Map<*,*>}
                    require(rows.map {it["file"]}.toSet()==setOf("csqtt_bridge.go","bridge_config.go")&&rows.size==2)
                    val manifest=(groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>).map {it as Map<*,*>}
                    rows.forEach {row->
                        val name=row["file"] as String
                        val input=archive.resolve(name)
                        require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
                        val digest=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(digest==row["sha256"]&&manifest.single {it["path"].toString().replace('\\','/')==name}["sha256"]==digest)
                    }
                    manifestPlaceholders["csqttAccountOptionsContract"]=1
                }
                if(kind=="csqtt25"){
                    require(csqtt25Stage!=null&&descriptor["packageVersionCode"].toString().toInt()>=4)
                    manifestPlaceholders["csqtt25PanelContract"]=1
                    if(csqtt25VersionsStage!=null)manifestPlaceholders["csqtt25VersionsContract"]=1
                }
                if(kind=="wdtt"&&descriptor["providerOptionsContract"]==1){
                    val input=packageStage.resolve("provider-options-input.go")
                    require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
                    val sha=MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                    require(sha==descriptor["providerOptionsInputSha256"])
                    val inputs=(groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>).map {it as Map<*,*>}
                    require(inputs.single {it["path"].toString().replace('\\','/')=="mcrf_wdtt.go"}["sha256"]==sha)
                    manifestPlaceholders["wdttProviderOptionsContract"]=1
                    if(descriptor["masqueContract"]==1){
                        val main=packageStage.resolve("masque-main-input.go")
                        require(main.isFile&&!Files.isSymbolicLink(main.toPath()))
                        val digest=MessageDigest.getInstance("SHA-256").digest(main.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(digest==descriptor["masqueMainInputSha256"]&&inputs.single {it["path"].toString().replace('\\','/')=="main.go"}["sha256"]==digest)
                        manifestPlaceholders["wdttMasqueContract"]=1
                    }
                }
                if(kind in setOf("csqtt","csqtt25")&&descriptor["processGroupContract"]==1) {
                    val inputs=(descriptor["processGroupInputs"] as? List<*>)?.map {it as Map<*,*>}?:error("CSQTT group input proof missing")
                    val expected=setOf("mcrf_process_group.go","mcrf_process_group_linux.go","mcrf_process_group_other.go","mcrf_child_input.go","csqtt_bridge.go")
                    require(inputs.map {it["file"]}.toSet()==expected&&inputs.size==expected.size)
                    val manifest=(groovy.json.JsonSlurper().parse(packageStage.resolve("source-manifest.json")) as List<*>).map {it as Map<*,*>}
                    inputs.forEach {input->
                        val name=input["file"] as String
                        val file=packageStage.resolve("process-group-inputs/$name")
                        require(file.isFile&&!Files.isSymbolicLink(file.toPath()))
                        val sha=MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(sha==input["sha256"]&&manifest.single {it["path"].toString().replace('\\','/')==name}["sha256"]==sha)
                    }
                    val bridge=packageStage.resolve("process-group-inputs/csqtt_bridge.go").readText()
                    require(bridge.contains("mcrfPrepareProcessGroup()")&&bridge.contains("processOwner.await(ctx)"))
                    if(descriptor["p3AbiAuthority"]!=null){
                        require(kind=="csqtt25"&&descriptor["p3AbiAuthority"]=="human-20261023-finish-current-fixes-then-p3-p4")
                        fun digest(input:File):String {
                            require(input.isFile&&!Files.isSymbolicLink(input.toPath()))
                            return MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        }
                        val originFile=packageStage.resolve("p3-abi-origin.json")
                        require(digest(originFile)==descriptor["p3AbiOriginSha256"])
                        val origin=groovy.json.JsonSlurper().parse(originFile) as Map<*,*>
                        require(origin["authority"]==descriptor["p3AbiAuthority"]&&origin["newOwnerExecution"]==false&&origin["newAbiRuntimeAccepted"]==false)
                        val freshFile=packageStage.resolve("new-abi-host-evidence.json")
                        require(digest(freshFile)==origin["hostEvidenceSha256"]&&origin["hostEvidenceSha256"]==descriptor["hostEvidenceSha256"])
                        val fresh=groovy.json.JsonSlurper().parse(freshFile) as Map<*,*>
                        require(fresh["state"]=="PASS_P3_CS25_ABI_HOST"&&fresh["failures"]==0&&fresh["skipped"]==0&&fresh["sourceManifestSha256"]==origin["sourceManifestSha256"])
                        require(digest(packageStage.resolve("abi-host-tests.jsonl"))==fresh["logSha256"]&&digest(packageStage.resolve("abi-input-receipt.json"))==fresh["inputReceiptSha256"])
                        val cases=(fresh["cases"] as List<*>).map {it.toString()}
                        require(cases.containsAll(listOf("Test25AdditionalAbiDescriptorsAreExactAndDistinct","Test25AdditionalAbiAndroidMustMatchWrapperArchitecture","Test25AdditionalAbiHeaderInspectionRejectsMalformedOrOtherGenerations","Test25AdditionalAbiRejectsCorrectHeaderWithWrongContent","Test25AdditionalAbiActualArtifacts/arm64-v8a","Test25AdditionalAbiActualArtifacts/armeabi-v7a","Test25AdditionalAbiActualArtifacts/x86_64")))
                        require(cases.containsAll(listOf("TestMcrfRawMTUCeilingPreservesSmallerServerValue","TestMcrfIPRelayBuffersOnOwnedSocket","TestMcrfSOCKSAdmissionQueuesAndResumes","TestMcrfRawMTUOnActualBulkUpload")))
                        val previous=file(origin["baselineReceipt"].toString())
                        require(previous.canonicalPath.replace('\\','/').startsWith("D:/MCRF/Builds/Android/"))
                        require(digest(previous)==origin["baselineReceiptSha256"])
                        val old=groovy.json.JsonSlurper().parse(previous) as Map<*,*>
                        require(old["kind"]=="csqtt25"&&old["sourceStable"]==true&&old["state"]=="COMPILED_NOT_EXECUTED"&&old["processGroupContract"]==1&&old["turnHashPoolContract"]==1)
                        for(key in listOf("processGroupInputs","turnFeatureInputs")){
	                            val reviewedChanges=if(key=="turnFeatureInputs")setOf("csqtt_bridge.go","internal/csqtt25/profile.go")else setOf("csqtt_bridge.go")
	                            fun identities(value:Any?)=(value as List<*>).map {it as Map<*,*>}.filter {it["file"] !in reviewedChanges}.map {it["file"].toString()+"="+it["sha256"]}.sorted()
                            require(identities(old[key])==identities(descriptor[key]))
	                            if(key=="turnFeatureInputs"){
	                                val profile=(descriptor[key] as List<*>).map {it as Map<*,*>}.single {it["file"]=="internal/csqtt25/profile.go"}
	                                require(profile["sha256"]==digest(file("../transports/swg/csqtt25/profile.go")))
	                            }
                        }
                        val oldBridge=packageStage.resolve("retained-performance-bridge.go")
                        val newBridge=packageStage.resolve("performance-bridge-input.go")
                        require(digest(oldBridge)==origin["oldPerformanceBridgeSha256"]&&digest(newBridge)==origin["newPerformanceBridgeSha256"])
                        require((old["processGroupInputs"] as List<*>).map {it as Map<*,*>}.single {it["file"]=="csqtt_bridge.go"}["sha256"]==origin["oldPerformanceBridgeSha256"])
                        require(manifest.single {it["path"]=="csqtt_bridge.go"}["sha256"]==origin["newPerformanceBridgeSha256"])
                        val tune="""
// One loopback IP relay, not every TURN worker. Keep a functioning
// socket if Android refuses an optional buffer request.
if tuneErr := mcrfConfigureIPRelaySocket(socket); tuneErr != nil {
 fmt.Printf("[IP-адаптер] Не удалось увеличить буфер: %v\n", tuneErr)
}
relay := make(chan struct{})
""".trimIndent()
                        var expectedBridge=oldBridge.readText().replace("\r\n","\n")
                        fun replaceBridgeExact(old:String,new:String){require(expectedBridge.split(old).size==2);expectedBridge=expectedBridge.replace(old,new)}
                        if(descriptor["performanceAlreadyApplied"]==true){
                            require(descriptor["workerNegotiationContract"]==1&&descriptor["serverTunTxQueueContract"]==1)
                            require(origin["performanceAlreadyApplied"]==true&&oldBridge.readText()==newBridge.readText())
                        }else{
                        replaceBridgeExact("\tif err != nil {\n\t\treturn err\n\t}\n\tprocessOwner, err := mcrfPrepareProcessGroup()", "\tif err != nil {\n\t\treturn err\n\t}\n\tmcrfNativeStreams.useChild()\n\tdefer mcrfNativeStreams.report(0)\n\tprocessOwner, err := mcrfPrepareProcessGroup()")
                        replaceBridgeExact("relay := make(chan struct{})",tune)
                        replaceBridgeExact("\t\tline := scanner.Text()\n\t\tif i := strings.Index(line, \"__CSQTT_EVENT__|READY|\")", "\t\tline := scanner.Text()\n\t\tif mcrfForwardChildStreams(line, c.McrfSampleStreamStats, mcrfNativeStreams) { continue }\n\t\tif i := strings.Index(line, \"__CSQTT_EVENT__|READY|\")")
                        require(newBridge.readText().replace("\r\n","\n")==expectedBridge){"Performance/stream-metrics change must not alter child ownership or CAPTCHA code"}
                        }
                        val oldRuntime=packageStage.resolve("retained-native-runtime.go")
                        val newRuntime=packageStage.resolve("abi-runtime-input.go")
                        require(digest(oldRuntime)==origin["oldRuntimeSha256"]&&digest(newRuntime)==origin["newRuntimeSha256"])
                        require(manifest.single {it["path"]=="internal/csqtt25/runtime.go"}["sha256"]==origin["newRuntimeSha256"])
                        require(digest(packageStage.resolve("source-manifest.json"))==origin["sourceManifestSha256"])
                        val marker="// Construction only:"
                        val before=oldRuntime.readText().replace("\r\n","\n");val after=newRuntime.readText().replace("\r\n","\n")
                        require(marker in before&&marker in after&&before.substringAfter(marker)==after.substringAfter(marker)){"ABI loader change altered process launch/retirement"}
                        val retained=packageStage.resolve("retained-p3-owner-evidence.json")
                        require(digest(retained)==origin["retainedEvidenceSha256"])
                        val proof=groovy.json.JsonSlurper().parse(retained) as Map<*,*>
                        require(proof["passed"]==true&&proof["sourceStable"]==true&&(proof["cases"] as List<*>).size==8)
                    }
                    if(descriptor["expansionAuthority"]!=null){
                        fun sha(path:java.io.File):String {
                            require(path.isFile&&!Files.isSymbolicLink(path.toPath()))
                            return MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        }
                        val closureFile=packageStage.resolve("retained-owned-closure.json")
                        require(sha(closureFile)==descriptor["retainedOwnerClosureSha256"])
                        val closure=groovy.json.JsonSlurper().parse(closureFile) as Map<*,*>
                        require(closure["newExecution"]==false&&sha(packageStage.resolve("retained-owned-bridge.go"))==closure["oldBridgeSha256"])
                        (closure["acceptedExecution"] as? Map<*,*>)?.let {accepted->
                            val prior=file(accepted["stage"].toString())
                            val allowed=if(kind=="csqtt25")"csqtt25-captcha-3826488249184e138badc91ec899e8b8" else "csqtt-captcha-d31a14c4338e4bbb96ef5def4e8dc80e"
                            require(prior.canonicalFile.parentFile==file("D:/MCRF/Builds/Android").canonicalFile&&prior.name==allowed)
                            require(sha(prior.resolve("receipt.json"))==accepted["receiptSha256"]&&
                                sha(prior.resolve("retained-owned-closure.json"))==accepted["closureSha256"]&&
                                sha(prior.resolve("expansion-affected-tests.jsonl"))==accepted["logSha256"])
                            require(sha(prior.resolve("process-group-inputs/csqtt_bridge.go"))==closure["oldBridgeSha256"])
                        }
                        val old=packageStage.resolve("retained-owned-bridge.go").readText()
                        fun execution(body:String):String {
                            val parser=body.indexOf("func readCSQTTConfig(");val run=body.indexOf("func runCSQTTBridge(")
                            require(parser>=0&&run>parser)
                            return body.substring(0,parser)+body.substring(run)
                        }
                        var currentExecution=execution(bridge).replace("\r\n","\n")
                        if(closure["requiresAffectedBridgeRecheck"]==true){
                            val start="return fmt.Errorf(\"cannot start bundled CSQTT transport: %s\", mcrfPublicChildFailure(c, err.Error()))"
                            val wait="""
	go func() {
		waitErr := command.Wait()
		if waitErr != nil && ctx.Err() == nil && command.ProcessState != nil { fmt.Printf("[CSQTT] child failure stage=transport exit=%d\n", command.ProcessState.ExitCode()) }
		writer.Close()
		select { case <-scanDone: case <-time.After(250 * time.Millisecond): }
		close(done)
	}()
""".trimIndent().prependIndent("\t")
                            val scan="""
		// Keep only bounded, sanitized failures, never a config/challenge dump.
		if message := mcrfPublicChildFailure(c, line); message != "" {
			fmt.Printf("[CSQTT] child error: %s\n", message)
		}
""".trimIndent().prependIndent("\t\t")
                            val oldScan="\t\t// Raw transport logs may contain hashes and captcha session tokens.\n\t\t// Only explicit public lifecycle messages are emitted by this adapter."
                            val tunnel="\tif c.NormalizeTunnel != nil {\n\t\tconfig, err = c.NormalizeTunnel(config)\n\t\tif err != nil { return err }\n\t}\n"
                            require(listOf(start,wait,scan,tunnel).all {currentExecution.contains(it)}){"Only the exact reviewed diagnostics/tunnel delta may retain helper evidence"}
                            currentExecution=currentExecution.replace(tunnel,"")
                            currentExecution=currentExecution.replace(start,"return errors.New(\"cannot start bundled CSQTT transport\")")
                                .replace(wait,"\tgo func() { command.Wait(); writer.Close(); close(done) }()").replace(scan,oldScan)
                            val freshStage=requireNotNull(csqtt25Stage)
                            val fresh=groovy.json.JsonSlurper().parse(freshStage.resolve("receipt.json")) as Map<*,*>
                            val freshCases=(fresh["affectedCases"] as List<*>).map {it.toString()}
                            require(fresh["sourceStable"]==true&&sha(freshStage.resolve("expansion-affected-tests.jsonl"))==fresh["affectedLogSha256"]&&
                                freshCases.containsAll(listOf("Test25SharedBridgeWaitsForOwnedTransportAndGrandchildCleanupAfterStop","Test25SharedBridgeSendsPrivateBootstrapAndHonorsOwnedStopCleanup","Test25TunnelOptionalPolicyDoesNotBecomeRevisionOrRouting","Test25TunnelIPv6DnsAndMalformedFramesAreHandledWithoutSecrets"))){"Changed diagnostic/tunnel execution requires NEW shared-bridge and frame evidence"}
                        }
                        require(execution(old).replace("\r\n","\n")==currentExecution){"Changed owner execution cannot retain old acceptance"}
                        val helpers=(closure["helpers"] as List<*>).map {it as Map<*,*>}
                        require(helpers.size==4&&helpers.map {it["file"]}.toSet()==expected-"csqtt_bridge.go")
                        helpers.forEach {helper->require(sha(packageStage.resolve("process-group-inputs/${helper["file"]}"))==helper["sha256"])}
                        val oldProof=packageStage.resolve("retained-owned-evidence.json")
                        require(sha(oldProof)==closure["retainedReceiptSha256"])
                        val proof=groovy.json.JsonSlurper().parse(oldProof) as Map<*,*>
                        require(proof["passed"]==true&&proof["sourceStable"]==true&&(proof["cases"] as List<*>).size==8)
                    }
                    if(descriptor["priority"]==2){
                        val readySha=providers.gradleProperty("p2SourceReadySha256").orNull
                        require(readySha!=null&&descriptor["sourceReadySha256"]==readySha){"CSQTT belongs to the SAME whole-P2 source batch"}
                        val proofFile=packageStage.resolve("process-group-evidence.json")
                        val hash=MessageDigest.getInstance("SHA-256").digest(proofFile.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(hash==descriptor["processGroupEvidenceSha256"])
                        val proof=groovy.json.JsonSlurper().parse(proofFile) as Map<*,*>
                        require(proof["priority"]==2&&proof["passed"]==true&&proof["sourceStable"]==true&&proof["sourceReadySha256"]==readySha&&
                            proof["state"] in setOf("OWNED_LINUX_GROUP_AND_INPUT_PASS_NOT_ANDROID","OWNED_ANDROID_KERNEL_PASS_APP_UNVERIFIED"))
                        if(proof["state"]=="OWNED_ANDROID_KERNEL_PASS_APP_UNVERIFIED")require(proof["newExecution"]==false&&proof["kernelEvidenceSha256"].toString().matches(Regex("[0-9a-f]{64}")))
                        val cases=(proof["cases"] as List<*>).map {it as String}
                        require(cases.size==8&&cases.distinct().size==8&&"TestMcrfProcessGroupLinuxRealAckAndWholeTreeRetirement" in cases)
                        val logSha=MessageDigest.getInstance("SHA-256").digest(packageStage.resolve("process-group-tests.log").readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}
                        require(logSha==proof["logSha256"])
                    }
                    manifestPlaceholders["csqttProcessGroupContract"]=1
                }
                require((descriptor["packageVersionCode"]==null)==(descriptor["packageVersionName"]==null)){"Incomplete frozen package version"}
                descriptor["packageVersionCode"]?.let {value->
                    val code=value.toString().toInt()
                    val name=descriptor["packageVersionName"] as? String ?: error("Frozen stage package version name missing")
                    require(code >= if(kind=="csqtt25")1 else 5)
                    require(name.matches(Regex("[0-9A-Za-z][0-9A-Za-z.+_-]{0,127}")))
                    versionCode=code;versionName=name
                }
                if(providers.gradleProperty("release08Receipt").isPresent){
                    val releaseVersions=mapOf(
                        "qwdtt" to (10 to "0.1.0-performance.10"),
                        "wdtt" to (10 to "0.1.0-performance.10"),
                        "csqtt" to (10 to "0.1.0-performance.10"),
                        "csqtt25" to (8 to "2.5.1-swgpanel-abi.8"))
                    releaseVersions[kind]?.let {(code,name)->versionCode=code;versionName=name}
                }
                if(kind=="wdtt"&&descriptor["affectedLogSha256"]!=null&&
                    manifestPlaceholders["wdttUnderlayContract"]==1){
                    versionCode=maxOf(11,descriptor["packageVersionCode"].toString().toInt())
                    versionName="0.1.0-wdtt-underlay.$versionCode"
                }
                if(kind=="csqtt25"&&csqtt25VersionsStage!=null){
                    // Do not reuse the installed 2.5.1-only module's versionCode.
                    versionCode=maxOf(9,descriptor["packageVersionCode"].toString().toInt())
                    versionName="2.5.1-2.5.3-swg.${versionCode}"
                }
            }
            if(kind in optionalKinds){manifestPlaceholders["optionalSourceCommit"]=optionalCommits.getValue(kind);manifestPlaceholders["optionalSourceRepository"] = if (kind == "xray") "throneproj/xray-core" else "throneproj/sing-box"}
            if(kind in optionalKinds){manifestPlaceholders["optionalIngress"] = if (kind == "xray") "authenticated-loopback-socks5-tcp-udp" else "authenticated-loopback-socks5-tcp"}
            if(kind in optionalStrictIngress||kind=="openflux"&&openfluxStrictIngress)manifestPlaceholders["workerSocksUdpSource"]=1
            if(kind in optionalKinds||kind=="protocols")manifestPlaceholders["optionalPhysicalNetwork"]=if(kind in optionalPhysicalModules)1 else 0
            if(kind=="protocols"){
                manifestPlaceholders["optionalSourceCommit"]="3d3d3db3a2ccef3b1a8eb71b831ed2461c54b94d"
                manifestPlaceholders["optionalSourceRepository"]="Leadaxe/sing-box-lx"
                manifestPlaceholders["optionalIngress"]="authenticated-loopback-socks5-tcp-udp"
                versionCode=1;versionName="protocols-3d3d3db-mcrf.1"
            }
            if(kind in primaryKinds){
                val d=primaryDescriptors[moduleKind(kind)] as? Map<*,*>
                if(d!=null){versionCode=d["versionCode"].toString().toInt();versionName=d["moduleVersion"].toString()}
                manifestPlaceholders["primaryCoreApi"] = if (kind == "singbox") 1 else 2
                manifestPlaceholders["primaryCoreEntry"] = if (kind == "singbox") "org.mcrf.engines.singbox.SingBoxEngine" else "org.mcrf.engines.steer.SteerEngine"
                manifestPlaceholders["primaryCoreAbis"]=(d?.get("abis") as? List<*>)?.joinToString(",")?:""
                manifestPlaceholders["primarySourceRepository"]=d?.get("sourceRepository")?:""
                manifestPlaceholders["primarySourceVersion"]=d?.get("sourceVersion")?:""
                manifestPlaceholders["primarySourceSha256"]=d?.get("sourceSha256")?:""
                manifestPlaceholders["steerSocksUdpSourcePort"]=if(kind=="steer"&&d?.get("socksUdpSourcePort").toString()=="1")1 else 0
                manifestPlaceholders["steerPrivateHelperProfile"]=if(kind=="steer"&&d?.get("privateHelperProfile").toString()=="1")1 else 0
            }
            manifestPlaceholders["openfluxSourceRepository"]=if(openfluxTeamStage!=null)"OpenFluxTeam/OpenFlux" else "p1neappleXpress/OpenFlux"
            manifestPlaceholders["openfluxSourceVersion"]=openfluxVersion;manifestPlaceholders["openfluxSourceCommit"]=openfluxCommit
            manifestPlaceholders["openfluxSourceOverlay"]=if(openfluxProvider!=null) "mcrf-provider-stage.$openfluxProviderNumber" else if(openfluxAck!=null) "mcrf-mailru-ack.1" else ""
            manifestPlaceholders["openfluxProviderDiagnostic"]=openfluxProviderNumber
            manifestPlaceholders["openfluxProviderDiagnosticCli"]=if(openfluxProvider!=null) "diagnostic-config-v$openfluxProviderNumber" else ""
            manifestPlaceholders["openfluxScriptUpdater"]=if(kind=="openflux"&&openfluxFreshProduction==null)openfluxScriptUpdater else 0
            manifestPlaceholders["openfluxOfficialScriptUpdater"]=if(kind=="openflux"&&openflux0171Stage!=null)2 else 0
            manifestPlaceholders["openfluxOfficialScriptUpdateCli"]=if(kind=="openflux"&&openflux0171Stage!=null)"official-pinned-v1" else ""
            manifestPlaceholders["openfluxVerification"]=if(kind=="openflux"&&openfluxCandidate!=null&&openfluxVersion=="v0.13.0")1 else 0
            manifestPlaceholders["openfluxObservation"]=if(kind=="openflux"&&openfluxCandidate!=null&&openfluxVersion=="v0.13.0")1 else 0
            if(kind=="openflux"&&openfluxCandidate!=null){applicationId="org.mcrf.engines.openflux.candidate";versionCode=5;versionName="0.1.0-dev.5-candidate"}
            if(kind=="openflux"&&openfluxCandidate!=null&&openfluxVersion=="v0.13.0"){versionCode=13;versionName="0.13.0-mcrf-candidate.13"}
            if(kind=="openflux"&&openfluxFreshProduction!=null){versionCode=14;versionName="0.13.0-mcrf.14"}
            if(kind=="openflux"&&openfluxTeamStage!=null){versionCode=15;versionName="0.16.0-mcrf.15"}
            if(kind=="openflux"){
                versionCode=if(openfluxStrictIngress)18 else if(openflux0171Stage!=null)17 else 16
                versionName="0.17.1-mcrf.$versionCode"
                manifestPlaceholders["openfluxUnderlayContract"]=if(openflux0171Stage!=null)1 else 0
            }
            if(kind=="openflux"&&openfluxPromotion!=null){versionCode=6;versionName="0.7.3-mcrf.6"}
            if(kind=="openflux"&&openfluxAck!=null){versionCode=7;versionName="0.7.3-mcrf.7"}
            if(kind=="openflux"&&openfluxProvider!=null){val code=7+openfluxProviderNumber;applicationId="org.mcrf.engines.openflux.diagnostic";versionCode=code;versionName="0.7.3-mcrf-diagnostic.$code"}
        }}
    }
    sourceSets.getByName("csqtt25").manifest.srcFile("EngineUpdateCsqtt25Manifest.xml")
    sourceSets.getByName("bs").manifest.srcFile("EngineUpdateBsManifest.xml")
    historicalKinds.forEach {kind->
        val historicalManifest=file("EngineUpdateCsqttHistoricalManifest.xml")
        require(historicalManifest.isFile){"Historical CSQTT generation/source manifest must be in the frozen integration snapshot"}
        sourceSets.getByName(kind).manifest.srcFile(historicalManifest)
    }
    sourceSets.getByName("s3bypass").manifest.srcFile("EngineUpdateS3BypassManifest.xml")
    sourceSets.getByName("vaydns").manifest.srcFile("EngineUpdateVayDnsManifest.xml")
    sourceSets.getByName("sstp").manifest.srcFile("EngineUpdateSstpManifest.xml")
    if(dnsttStage!=null)sourceSets.getByName("dnstt").manifest.srcFile("EngineUpdateDnsttManifest.xml")
    if(olcrtcStage!=null)sourceSets.getByName("olcrtc").manifest.srcFile("EngineUpdateOlcrtcManifest.xml")
    sourceSets.getByName("masterdnsvpn").manifest.srcFile("EngineUpdateMasterDnsManifest.xml")
    sourceSets.getByName("slipstream").manifest.srcFile("EngineUpdateSlipstreamManifest.xml")
    if(csqttLegacyStage!=null)sourceSets.getByName("csqtt").manifest.srcFile("EngineUpdateCsqttLegacyManifest.xml")
    swgStages.keys.forEach{kind->sourceSets.getByName(kind).manifest.srcFile("EngineUpdateSwgManifest.xml")}
    sourceSets.getByName("main").jniLibs.directories.clear()
    if(openfluxProvider!=null)sourceSets.getByName("main").assets.directories.clear()
    optionalKinds.forEach{kind->sourceSets.getByName(kind).manifest.srcFile(file("EngineUpdateOptionalManifest.xml"));sourceSets.getByName(kind).assets.directories.add(file("../optional-cores/licenses").absolutePath)}
    sourceSets.getByName("protocols").manifest.srcFile(file("EngineUpdateOptionalManifest.xml"))
    if(protocolsStage!=null)sourceSets.getByName("protocols").assets.directories.add(protocolsStage.resolve("licenses").absolutePath)
    sourceSets.getByName("tgws").manifest.srcFile(file("EngineUpdateTelegramManifest.xml"))
    primaryKinds.forEach{kind->
        val descriptor=primaryDescriptors[moduleKind(kind)] as? Map<*,*>
        val manifest=file("EngineUpdatePrimaryManifest.xml")
        val selected=if(descriptor?.get("originalCarrierContract").toString()=="1") {
            layout.buildDirectory.file("generated/original-carrier/$kind/AndroidManifest.xml").get().asFile.apply {
                parentFile.mkdirs()
                writeText(manifest.readText().replace("</application>","<meta-data android:name=\"org.mcrf.engine.original-carrier-bridge\" android:value=\"owned_original_ip_stack_v1\" /></application>"))
            }
        }else manifest
        sourceSets.getByName(kind).manifest.srcFile(selected)
        primaryStage?.let{stage->sourceSets.getByName(kind).assets.directories.add(stage.resolve("${moduleKind(kind)}/licenses").absolutePath)}
    }
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = true } }
    packaging { jniLibs { useLegacyPackaging = true; keepDebugSymbols += "**/*.so" } }
    buildTypes { release { if(project.findProperty("testRelease") == "true") signingConfig = signingConfigs.getByName("debug") } }
}
androidComponents {
    // A candidate can never leak into a release build or the other engine packages.
    beforeVariants(selector().all()){variant->
        if(variant.productFlavors.any{it.second=="bs"}&&bsDescriptor==null)variant.enable=false
        if(variant.productFlavors.any {it.second in historicalKinds&&(it.second !in historicalStages||(variant.buildType!="debug"&&!historicalReleaseAllowed&&!p3p4HistoricalCandidateAllowed&&!release08HistoricalCandidateAllowed))})variant.enable=false
        if(variant.productFlavors.any{it.second=="csqtt25"}&&(csqtt25Stage==null||!csqtt25Gate))variant.enable=false
        if(variant.productFlavors.any{it.second=="s3bypass"}&&s3BypassStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second=="vaydns"}&&vayDnsStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second=="sstp"}&&sstpStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second=="masterdnsvpn"}&&masterDnsStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second=="slipstream"}&&slipstreamStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second in optionalKinds}&&(optionalStage==null||!optionalGate))variant.enable=false
        if(variant.productFlavors.any{it.second=="protocols"}&&protocolsStage==null)variant.enable=false
        if(variant.productFlavors.any{it.second in primaryKinds&&(!primaryGate||moduleKind(it.second) !in primaryDescriptors)})variant.enable=false
        if(providers.gradleProperty("p2SteerCandidate").orNull=="true"&&variant.productFlavors.any {it.second=="steer"}&&variant.buildType!="debug"&&!historicalReleaseAllowed)variant.enable=false
        if(variant.productFlavors.any{it.second=="tgws"}&&!telegramGate)variant.enable=false
        if(openfluxCandidate!=null&&(variant.buildType!="debug"||variant.productFlavors.none{it.second=="openflux"}))variant.enable=false
        if(openfluxFreshProduction!=null&&(variant.buildType!="release"||variant.productFlavors.none{it.second=="openflux"}))variant.enable=false
        if(openfluxTeamStage!=null&&(variant.buildType!="release"||variant.productFlavors.none{it.second=="openflux"}))variant.enable=false
        if(openfluxProvider!=null&&variant.productFlavors.none{it.second=="openflux"})variant.enable=false
    }
    onVariants(selector().all()){variant->
    if (providers.gradleProperty("compactEngineDex").orNull == "true")
        variant.packaging.dex.useLegacyPackaging.set(true)
    val kind=variant.productFlavors.first{it.first=="engine"}.second
    // Debug peer executables are reserved for their own protocol test packages.
    if(kind!="openflux"||openflux0171Stage!=null)
        variant.packaging.jniLibs.excludes.add("**/libopenflux_testserver.so")
    if(kind!="dnstt"||dnsttDescriptor?.get("dnsttUnderlayContract")==1)
        variant.packaging.jniLibs.excludes.add("**/libdnstt_testserver.so")
    if(kind=="bs"){
        variant.sources.jniLibs?.addGeneratedSourceDirectory(requireNotNull(bsStage),StageBsEngine::jniDirectory)
        variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(bsStage),StageBsEngine::assetsDirectory)
        variant.outputs.forEach{output->output.enabled.set(output.filters.any{it.filterType==com.android.build.api.variant.FilterConfiguration.FilterType.ABI})}
    }
    if(kind=="s3bypass")variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(s3Notices),StageEngineS3Notices::outputDirectory)
    if(kind=="vaydns")variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(vayDnsNotices),StageEngineS3Notices::outputDirectory)
    if(kind=="sstp")variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(sstpNotices),StageEngineS3Notices::outputDirectory)
    if(kind=="dnstt"&&dnsttNotices!=null)variant.sources.assets?.addGeneratedSourceDirectory(dnsttNotices,StageEngineS3Notices::outputDirectory)
    if(kind=="olcrtc"&&olcrtcNotices!=null)variant.sources.assets?.addGeneratedSourceDirectory(olcrtcNotices,StageEngineS3Notices::outputDirectory)
    if(kind=="masterdnsvpn")variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(masterDnsNotices),StageEngineS3Notices::outputDirectory)
    if(kind=="slipstream")variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(slipstreamNotices),StageEngineS3Notices::outputDirectory)
    if(variant.buildType=="debug"&&(kind in swgStages||kind=="csqtt"&&csqttLegacyStage!=null||kind=="csqtt25"&&csqtt25Stage!=null))
        captchaMergedAssets[kind]=variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.ASSETS)
    if(kind=="csqtt"&&csqttLegacyNotices!=null)variant.sources.assets?.addGeneratedSourceDirectory(csqttLegacyNotices,StageEngineCsqtt25Notices::outputDirectory)
    historicalNotices[kind]?.let {notices->variant.sources.assets?.addGeneratedSourceDirectory(notices,StageEngineCsqtt25Notices::outputDirectory)}
    swgNotices[kind]?.let{notices->variant.sources.assets?.addGeneratedSourceDirectory(notices,StageEngineSwgNotices::outputDirectory)}
    if(kind=="csqtt25"){
        variant.outputs.forEach{output->
            val abis=output.filters.filter{it.filterType==com.android.build.api.variant.FilterConfiguration.FilterType.ABI}
            output.enabled.set(if(abis.isEmpty())csqtt25StagedAbis==csqtt25NativePins.keys else abis.all{it.identifier in csqtt25StagedAbis})
        }
        variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(csqtt25Notices),StageEngineCsqtt25Notices::outputDirectory)
    }
    if(kind=="openflux"&&openfluxProvider!=null){
        variant.outputs.forEach{output->
            output.enabled.set(output.filters.any{it.filterType==com.android.build.api.variant.FilterConfiguration.FilterType.ABI&&it.identifier=="arm64-v8a"})
        }
        variant.sources.assets?.addGeneratedSourceDirectory(requireNotNull(providerNotices),StageEngineProviderNotices::outputDirectory)
    }
    if(kind in primaryKinds){
        val descriptor=primaryDescriptors[moduleKind(kind)] as Map<*,*>
        val abis=(descriptor["abis"] as List<*>).map{it.toString()}.toSet()
        variant.outputs.forEach{output->
            if(output.filters.any{it.filterType==com.android.build.api.variant.FilterConfiguration.FilterType.ABI&&it.identifier !in abis})output.enabled.set(false)
        }
    }
    if(kind !in primaryKinds&&kind!="bs")variant.sources.jniLibs?.addGeneratedSourceDirectory(engineStages.getValue(kind),StageEngineJni::outputDirectory)
    if(kind=="tgws")variant.sources.assets?.addGeneratedSourceDirectory(telegramNotices,StageEngineTelegramNotices::outputDirectory)
    if(openfluxCandidate!=null&&openfluxVersion!="v0.13.0"&&variant.buildType=="debug"&&kind=="openflux"){
        val fixture=tasks.register<StageEngineJni>("prepareOpenfluxCandidateFixture"){
            inputDirectory.set(openfluxCandidate.resolve("fixtures"));outputDirectory.set(layout.buildDirectory.dir("generated/engine-fixtures/openflux"));libraries.set(listOf("libopenflux_testserver.so"))
        }
        variant.sources.jniLibs?.addGeneratedSourceDirectory(fixture,StageEngineJni::outputDirectory)
    }
}}
if(primaryStage!=null&&primaryGate){
    val primaryDirectory=requireNotNull(primaryStage)
    primaryKinds.filter{moduleKind(it) in primaryDescriptors}.forEach{kind->
        // Parent-defined contract resolves D8 references without a second SPI inside the module APK.
        dependencies.add("${kind}CompileOnly",project(":primary-spi"))
        dependencies.add("${kind}Implementation",files(primaryDirectory.resolve("${moduleKind(kind)}/runtime.aar"),primaryDirectory.resolve("${moduleKind(kind)}/adapter.aar")))
        if(kind=="singbox") {
            // This precompiled adapter is invisible to the host's R8 pass.
            // Ship its runtime rather than relying on host Kotlin names/methods
            // surviving minification. The shared SPI stays parent-defined.
            dependencies.add("${kind}Implementation","org.jetbrains.kotlin:kotlin-stdlib:2.2.10")
        }
    }
}
// This reviewed Steer runtime contains Kotlin 2.2.10 and the exact annotations-13 classes.
// Exclude only redundant external copies in Steer configurations; app/singbox stay untouched.
val steerDescriptor=primaryDescriptors["steer"] as? Map<*,*>
val steerRuntimePin=(steerDescriptor?.get("artifacts") as? List<*>)?.map{it as Map<*,*>}?.singleOrNull{it["file"]=="runtime.aar"}?.get("sha256")
val reviewedFatSteerRuntimePins=setOf(
    // P049 parser-only native correction; non-JNI contents equal the accepted P1 runtime.
    "3e8141dc96ec6a924c10262c56a99eccf24ab68448653d4ab351984b9f23fd43",
    "38958fba063b2fcc8633e55aa69489585429f60c2ed5118478b3242d35bfab11",
    // dev.5 changes only the runtime manifest namespace; all 13 other entries match dev.4.
    "fdc3e44e638a8df4cd9ac5b85654148af8c5ca83e18a7e14b8ef11c2bcd2423c"
)
val p1SteerCandidate = providers.gradleProperty("p1SteerCandidate").orNull == "true"
val p2SteerCandidate = providers.gradleProperty("p2SteerCandidate").orNull == "true"
require(!(p1SteerCandidate&&p2SteerCandidate)){"Candidate priorities cannot be combined"}
require(steerDescriptor?.get("p2Candidate")!=true||p2SteerCandidate){"P2 primary stage requires its own common candidate gate"}
val candidateFatRuntimeVerified = if(p1SteerCandidate||p2SteerCandidate){
    val priority=if(p2SteerCandidate)2 else 1
    val prefix="p$priority"
    val directory=requireNotNull(primaryStage)
    val descriptor=requireNotNull(steerDescriptor)
    val gateFile=file(requireNotNull(providers.gradleProperty("${prefix}SourceReadyReceipt").orNull))
    val expectedSha=requireNotNull(providers.gradleProperty("${prefix}SourceReadySha256").orNull)
    require(expectedSha.matches(Regex("[0-9a-f]{64}"))&&gateFile.isAbsolute&&gateFile.absoluteFile.normalize()==gateFile.canonicalFile&&
        gateFile.canonicalFile.parentFile==rootProject.file("coordination").canonicalFile&&
        (if(p2SteerCandidate)gateFile.name=="p2-progress-2026-10-20.json" else gateFile.name.matches(Regex("p1-progress-[0-9]{4}-[0-9]{2}-[0-9]{2}\\.json")))&&gateFile.isFile&&gateFile.length() in 1L..262144L&&
        !Files.isSymbolicLink(gateFile.toPath()))
    val gateBytes=gateFile.readBytes()
    require(MessageDigest.getInstance("SHA-256").digest(gateBytes).joinToString(""){"%02x".format(it.toInt()and 255)}==expectedSha)
    val gate=groovy.json.JsonSlurper().parse(gateBytes) as Map<*,*>
    val nativeGateSha=descriptor["${prefix}ReadinessSha256"]
    if(nativeGateSha!=expectedSha){
        require(!p2SteerCandidate){"P2 candidate requires the exact frozen common-source gate"}
        val original=file(requireNotNull(providers.gradleProperty("p1NativeSourceReadyReceipt").orNull))
        val originalSha=requireNotNull(providers.gradleProperty("p1NativeSourceReadySha256").orNull)
        require(originalSha==nativeGateSha&&originalSha.matches(Regex("[0-9a-f]{64}"))&&
            original.canonicalFile==original.absoluteFile.normalize()&&original.parentFile.canonicalFile==directory.canonicalFile&&
            original.name=="original-p1-readiness.json"&&original.isFile&&original.length() in 1L..262144L&&!Files.isSymbolicLink(original.toPath()))
        val bytes=original.readBytes()
        require(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt()and 255)}==originalSha)
        val before=groovy.json.JsonSlurper().parse(bytes) as Map<*,*>
        val deviceMetadata=setOf("allowCommonDeviceVerification","commonVerificationReceipt","deviceVerificationAuthority","humanDeviceReply","phase")
        require(before.filterKeys {it !in deviceMetadata}==gate.filterKeys {it !in deviceMetadata})
    }
    require(primaryGate&&descriptor["${prefix}Candidate"]==true&&descriptor["p${3-priority}Candidate"]!=true&&gate["priority"].toString()==priority.toString()&&
        gate["verificationAuthority"]==(if(p2SteerCandidate)"human-20261020-p2-whole-source-before-common-verification" else "human-20261019-p1-whole-source-before-common-verification")&&
        listOf("sourceReady","readyForBuild","allowCommonVerification","nativeSourceReady","allowNativeCandidateBuild","allowApkBuild").all {gate[it]==true})
    if(p2SteerCandidate){
        val candidateCode=gate["steerCandidateVersionCode"].toString().toInt()
        require(candidateCode>=13&&descriptor["versionCode"].toString()==candidateCode.toString()&&descriptor["moduleVersion"]=="0.3.3-p2-candidate.$candidateCode")
        val items=(gate["items"] as List<*>).map {it as Map<*,*>}
        require(items.map {it["id"].toString()}.sorted()==listOf("11","2","20","6","7")&&items.all {it["sourceReady"]==true})
    }
    val pins=mapOf(
        "com.squareup.okhttp3:okhttp:4.12.0" to "b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0",
        "com.squareup.okio:okio-jvm:3.6.0" to "67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412",
        "org.jetbrains.kotlin:kotlin-stdlib:2.2.10" to "9c67cc79efd6b9215b49d2a4308f5f3433537376c7c88e89bdd6729bd096e61a",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7:1.9.10" to "ac6361bf9ad1ed382c2103d9712c47cdec166232b4903ed596e8876b0681c9b7",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.9.10" to "a4c74d94d64ce1abe53760fe0389dd941f6fc558d0dab35e47c085a11ec80f28",
        "org.jetbrains:annotations:13.0" to "ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478")
    val dependencies=(descriptor["bundledDependencies"] as List<*>).map {it as Map<*,*>}
    require(dependencies.size==pins.size&&dependencies.map{it["coordinate"]}.toSet()==pins.keys)
    val owned=hashSetOf<String>()
    ZipFile(directory.resolve("steer/runtime.aar")).use {aar->
        if(p2SteerCandidate){
            val caps=aar.getInputStream(requireNotNull(aar.getEntry("assets/steer-capabilities.json"))).use {stream->
                groovy.json.JsonSlurper().parse(stream) as Map<*,*>
            }
            require(caps["mcrf_snapshot_model"].toString()=="2"&&caps["candidate_only"]==true&&caps["runtime_accepted"]==false&&
                caps["independent_probe"]=="native_https_204_parallel_fresh_worker_v1"){"Exact unaccepted P2 independent-probe candidate required"}
        }
        val runtime=aar.getInputStream(requireNotNull(aar.getEntry("classes.jar"))).use {stream->ZipInputStream(stream).use {jar->
            buildMap<String,ByteArray>{while(true){val entry=jar.nextEntry?:break;if(entry.name.endsWith(".class")&&(entry.name.startsWith("kotlin/")||entry.name.startsWith("org/jetbrains/annotations/")))put(entry.name,jar.readBytes())}}
        }}
        dependencies.forEach {row->
            val coordinate=row["coordinate"].toString();val relative=row["file"].toString()
            require(row["sha256"]==pins[coordinate]&&relative=="bundled/"+coordinate.replace(':','_')+".jar")
            val source=directory.resolve("steer/$relative")
            require(source.isFile&&source.absoluteFile.normalize()==source.canonicalFile&&!Files.isSymbolicLink(source.toPath())&&source.length() in 1L..16777216L)
            require(MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString(""){"%02x".format(it.toInt()and 255)}==pins[coordinate])
            ZipFile(source).use {jar->jar.entries().asSequence().filter {it.name.endsWith(".class")&&(it.name.startsWith("kotlin/")||it.name.startsWith("org/jetbrains/annotations/"))&&!it.name.startsWith("META-INF/")}.forEach {entry->
                val value=jar.getInputStream(entry).use {it.readBytes()};require(runtime[entry.name]?.contentEquals(value)==true){"P1 fat runtime dependency class differs"};owned+=entry.name
            }}
        }
        require(runtime.isNotEmpty()&&runtime.keys==owned){"P1 runtime contains unpinned Kotlin/annotation classes"}
    }
    true
}else false
// New P3 native-only candidate has its OWN source/fixture gate. Do not reopen
// P1/P2 authority or pretend their old runtime accepted the new SOCKS code.
val p3SteerFatRuntimeVerified=if(steerDescriptor?.get("p3SocksCandidate")==true){
    require(providers.gradleProperty("p3SteerSocksGate").orNull=="true"&&!p1SteerCandidate&&!p2SteerCandidate)
    val release08Steer=steerDescriptor?.get("versionCode").toString()=="17"
    val gate=groovy.json.JsonSlurper().parse(file(if(release08Steer)"../coordination/release08.json" else "../coordination/p3-p4-2026-10-23.json")) as Map<*,*>
    val retainedUserFixes=(gate["userFixes26"] as? Map<*,*>)?.let {it["authority"] in setOf("human-20261026-four-ui-fixes-csqtt-analysis","human-20261026-bs-sites-vk-layout-polish")&&it["sourceReady"]==true}==true&&
        gradle.startParameter.taskNames.none {it.startsWith(":engines:")}
    require(gate["sourceReady"]==true&&gate["allowCommonVerification"]==true&&(gate["allowNativeCandidateBuild"]==true||retainedUserFixes))
    if(release08Steer)require(gate["authority"]=="human-20261029-local-test-then-release08"&&gate["nativeGraphReady"]==true)
    val descriptor=requireNotNull(steerDescriptor);val directory=requireNotNull(primaryStage).resolve("steer")
    require(descriptor["versionCode"].toString() in setOf("15","16","17")&&descriptor["socksUdpSourcePort"].toString()=="1")
    val privateHelper=descriptor["versionCode"].toString() in setOf("16","17")
    if(privateHelper)require(descriptor["privateHelperProfile"].toString()=="1")
    fun digest(file:File):String{
        require(file.isFile&&!Files.isSymbolicLink(file.toPath()))
        val hash=MessageDigest.getInstance("SHA-256");file.inputStream().use {input->val buffer=ByteArray(65536);while(true){val n=input.read(buffer);if(n<0)break;hash.update(buffer,0,n)}}
        return hash.digest().joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    val proofFile=directory.resolve("p3-socks-proof.json");require(digest(proofFile)==descriptor["p3SocksProofSha256"])
    val proof=groovy.json.JsonSlurper().parse(proofFile) as Map<*,*>
    require(proof["state"]=="VERIFIED_NEW_SOCKS_C_ONLY"&&proof["version"].toString()=="1"&&proof["nonNativeUnchanged"]==true&&proof["abiExecuted"]=="x86_64")
    require(proof["sourceManifestSha256"]==descriptor["sourceSha256"]&&digest(directory.resolve("source-manifest.json"))==proof["sourceManifestSha256"])
    require(digest(directory.resolve("retained-runtime.aar"))==proof["retainedRuntimeSha256"]&&digest(directory.resolve("adapter.aar"))==proof["retainedAdapterSha256"])
    val cases=setOf("mcrf_socks_udp_test","mcrf_socks_local_udp_test","mcrf_socks_udp_wire_test")+(if(privateHelper)setOf("mcrf_private_socks_profile_test")else emptySet())
    if(privateHelper){
        require(proof["privateHelperProfile"].toString()=="1")
        val retained=proof["retainedSocks"] as? Map<*,*>
        if(retained!=null)require(retained["unchangedFixtureSources"]==true&&retained["testsReplayed"]==false&&retained["receiptSha256"].toString().matches(Regex("[a-f0-9]{64}")))
        else require(descriptor["versionCode"].toString()=="17"){"Only Steer17 may replace retained SOCKS evidence with four fresh fixtures"}
    }
    require((proof["cases"] as List<*>).toSet()==cases)
    val attempts=(proof["attempts"] as List<*>).map{it as Map<*,*>};require(attempts.size==cases.size)
    cases.forEach {name->val row=attempts.single{it["case"]==name};require(row["exit"].toString()=="0"&&row["abi"]=="x86_64"&&row["log"]=="$name.log"&&digest(directory.resolve("$name.log"))==row["logSha256"])}
    ZipFile(directory.resolve("retained-runtime.aar")).use {old->ZipFile(directory.resolve("runtime.aar")).use {fresh->
        val names=old.entries().asSequence().map{it.name}.toList();val replacements=setOf("jni/arm64-v8a/libsteer_vpn.so","jni/x86_64/libsteer_vpn.so")
        require(names.size==names.toSet().size&&names.toSet()==fresh.entries().asSequence().map{it.name}.toSet()&&names.containsAll(replacements))
        names.filter{it !in replacements}.forEach {name->
            val a=old.getEntry(name);val b=fresh.getEntry(name);require(a.size==b.size)
            val left=old.getInputStream(a).use{MessageDigest.getInstance("SHA-256").digest(it.readBytes())}
            val right=fresh.getInputStream(b).use{MessageDigest.getInstance("SHA-256").digest(it.readBytes())};require(left.contentEquals(right)){"P3 changed retained Java/assets/TLS helper"}
        }
        val native=(proof["nativeArtifacts"] as List<*>).map{it as Map<*,*>};require(native.size==2)
        listOf("arm64-v8a","x86_64").forEach {abi->val row=native.single{it["abi"]==abi&&it["file"]=="$abi/libsteer_vpn.so"};val entry=fresh.getEntry("jni/$abi/libsteer_vpn.so");require(entry.size==row["bytes"].toString().toLong());require(fresh.getInputStream(entry).use{MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString(""){b->"%02x".format(b.toInt()and 255)}}==row["sha256"])}
    }}
    // Same pinned fat-Java ownership as the accepted runtime, independently
    // checked here so no unreviewed bundled classes enter through a new proof.
    val pins=mapOf(
        "com.squareup.okhttp3:okhttp:4.12.0" to "b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0",
        "com.squareup.okio:okio-jvm:3.6.0" to "67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412",
        "org.jetbrains.kotlin:kotlin-stdlib:2.2.10" to "9c67cc79efd6b9215b49d2a4308f5f3433537376c7c88e89bdd6729bd096e61a",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk7:1.9.10" to "ac6361bf9ad1ed382c2103d9712c47cdec166232b4903ed596e8876b0681c9b7",
        "org.jetbrains.kotlin:kotlin-stdlib-jdk8:1.9.10" to "a4c74d94d64ce1abe53760fe0389dd941f6fc558d0dab35e47c085a11ec80f28",
        "org.jetbrains:annotations:13.0" to "ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478")
    val dependencies=(descriptor["bundledDependencies"] as List<*>).map{it as Map<*,*>};require(dependencies.size==pins.size&&dependencies.map{it["coordinate"]}.toSet()==pins.keys)
    ZipFile(directory.resolve("runtime.aar")).use {aar->
        val runtime=aar.getInputStream(requireNotNull(aar.getEntry("classes.jar"))).use {stream->ZipInputStream(stream).use {jar->buildMap<String,ByteArray>{while(true){val entry=jar.nextEntry?:break;if(entry.name.endsWith(".class")&&(entry.name.startsWith("kotlin/")||entry.name.startsWith("org/jetbrains/annotations/")))put(entry.name,jar.readBytes())}}}}
        val owned=hashSetOf<String>()
        dependencies.forEach {row->val coordinate=row["coordinate"].toString();val relative="bundled/"+coordinate.replace(':','_')+".jar";require(row["file"]==relative&&row["sha256"]==pins[coordinate]&&digest(directory.resolve(relative))==pins[coordinate])
            ZipFile(directory.resolve(relative)).use {jar->jar.entries().asSequence().filter{it.name.endsWith(".class")&&(it.name.startsWith("kotlin/")||it.name.startsWith("org/jetbrains/annotations/"))}.forEach {entry->val bytes=jar.getInputStream(entry).use{it.readBytes()};require(runtime[entry.name]?.contentEquals(bytes)==true);owned+=entry.name}}
        };require(runtime.isNotEmpty()&&runtime.keys==owned)
    }
    true
}else false
val steerLiveTcpContract=steerDescriptor?.get("liveTcpContract")
require(steerLiveTcpContract==null||(steerLiveTcpContract.toString()=="1"&&
    steerDescriptor?.get("versionCode")?.toString()=="22"&&steerDescriptor?.get("vpnOwnerIsolation")?.toString()=="1"&&
    steerDescriptor?.get("liveTcpProofSha256")?.toString()?.matches(Regex("[0-9a-f]{64}"))==true)) {
    "Steer live TCP requires the source-bound owner candidate 22"
}
val ownerSteerFatRuntimeVerified=if(steerDescriptor?.get("vpnOwnerIsolation")?.toString()=="1"){
    val verifier=when {
        steerLiveTcpContract!=null -> "live_tcp_producer.py"
        steerDescriptor?.get("happAsIsContract")?.toString()=="1" -> "provider_happ_asis_producer.py"
        steerDescriptor?.get("geoSelectorLimit")?.toString()=="2048" -> "provider_geo_scale_producer.py"
        steerDescriptor?.get("geoSelectorLimit")?.toString()=="256" -> "provider_geo_batch_producer.py"
        steerDescriptor?.get("geoSelectorAttributes")?.toString()=="1" -> "provider_geo_producer.py"
        else -> "owner_isolation_producer.py"
    }
    val command=mutableListOf("python","-B",file("../primary-cores/steer/$verifier").absolutePath,
        "--verify",requireNotNull(primaryStage).absolutePath)
    if(steerLiveTcpContract!=null) {
        val donor=providers.gradleProperty("steerLiveTcpNativeDonor").orNull
        require(!donor.isNullOrBlank()) {"Steer live TCP requires the retained isolated native donor"}
        command.addAll(listOf("--native-donor",file(donor).absolutePath,"--candidate-code","22"))
    }
    val check=ProcessBuilder(command).redirectErrorStream(true).start()
    val output=check.inputStream.bufferedReader().use{it.readText()}
    require(check.waitFor()==0){"Steer owner-isolation package refused: $output"}
    true
}else false
if(primaryGate&&(steerRuntimePin in reviewedFatSteerRuntimePins||candidateFatRuntimeVerified||p3SteerFatRuntimeVerified||ownerSteerFatRuntimeVerified)){
    configurations.configureEach {
        if(name.startsWith("steer")){
            listOf("kotlin-stdlib","kotlin-stdlib-jdk7","kotlin-stdlib-jdk8","kotlin-stdlib-common").forEach{module->exclude(group="org.jetbrains.kotlin",module=module)}
            exclude(group="org.jetbrains",module="annotations")
        }
    }
}
if(ownerSteerFatRuntimeVerified&&steerDescriptor?.get("geoSelectorAttributes")?.toString()=="1"){
    // The retained fat AAR does not propagate dependency META-INF/proguard.
    // Restore only OkHttp's exact upstream consumer rules from its verified JAR.
    val rules=file("../primary-cores/steer/okhttp3-4.12.0.pro")
    ZipFile(requireNotNull(primaryStage).resolve("steer/bundled/com.squareup.okhttp3_okhttp_4.12.0.jar")).use {jar->
        val upstream=jar.getInputStream(requireNotNull(jar.getEntry("META-INF/proguard/okhttp3.pro"))).use {it.readBytes()}
        require(rules.readBytes().contentEquals(upstream)){"Steer OkHttp consumer rules differ from the pinned dependency"}
    }
    android.productFlavors.getByName("steer").proguardFiles(rules)
}

if(p2SteerCandidate&&historicalReleaseAllowed){
    android.productFlavors.getByName("steer").apply {versionCode=14;versionName="0.3.3-mcrf.14"}
}
if(optionalStage!=null&&historicalReleaseAllowed){
    android.productFlavors.getByName("xray").apply {versionCode=6;versionName="0.1.0-mcrf.6"}
    android.productFlavors.getByName("tlscore").apply {versionCode=7;versionName="0.1.0-mcrf.7"}
}
optionalPhysicalModules.forEach {kind->
    android.productFlavors.getByName(kind).apply {
        versionCode=if(kind=="xray")7 else 8
        versionName="0.1.0-mcrf.$versionCode"
    }
}
optionalStrictIngress.forEach {kind->
    android.productFlavors.getByName(kind).apply {
        versionCode=if(kind=="xray")8 else 9
        versionName="0.1.0-mcrf.$versionCode"
    }
}
if(swgStages.isNotEmpty()){
    tasks.register("verifySwgNativeCandidates"){
        swgStages.keys.forEach{kind->val cap=kind.replaceFirstChar{it.uppercase()};dependsOn("merge${cap}DebugNativeLibs","process${cap}DebugResources","merge${cap}DebugAssets","prepare${cap}Notices")}
        doLast{swgStages.forEach{(kind,stage)->
            val descriptor=groovy.json.JsonSlurper().parse(stage.resolve("receipt.json")) as Map<*,*>
            descriptor["packageVersionCode"]?.let {code->
                val flavor=android.productFlavors.getByName(kind)
                require(flavor.versionCode==code.toString().toInt()&&flavor.versionName==descriptor["packageVersionName"]){"Frozen module version was not applied to $kind"}
                println("SWG_CANDIDATE_VERSION: $kind; ${flavor.versionCode}; ${flavor.versionName}")
            }
            val cap=kind.replaceFirstChar{it.uppercase()}
            val root=layout.buildDirectory.dir("intermediates/merged_native_libs/${kind}Debug/merge${cap}DebugNativeLibs/out/lib").get().asFile
            val expected=listOf("arm64-v8a","armeabi-v7a","x86_64").map{"$it/lib$kind.so"}.toSet()
            require(root.walkTopDown().filter{it.isFile&&it.extension=="so"}.map{it.relativeTo(root).invariantSeparatorsPath}.toSet()==expected){"Standalone package contains an unrelated engine or missing ABI"}
            expected.forEach{name->require(MessageDigest.getInstance("SHA-256").digest(root.resolve(name).readBytes()).contentEquals(MessageDigest.getInstance("SHA-256").digest(stage.resolve(name).readBytes())))}
            val merged=requireNotNull(captchaMergedAssets[kind]).get().asFile.resolve("licenses/$kind-LICENSE")
            require(merged.isFile&&merged.readBytes().contentEquals(stage.resolve("licenses/$kind-LICENSE").readBytes())){"Merged original license missing or changed for $kind at ${merged.invariantSeparatorsPath}"}
            println("SWG_CANDIDATE_VERIFIED: $kind; exact3native/3ABI; mergednotices; noAPK/noexecution")
        }}
    }
}
if(csqttLegacyStage!=null){
    tasks.register("verifyCsqttLegacyCandidate"){
        dependsOn("mergeCsqttDebugNativeLibs","processCsqttDebugResources","mergeCsqttDebugAssets","prepareCsqttLegacyNotices")
        doLast{
            val root=layout.buildDirectory.dir("intermediates/merged_native_libs/csqttDebug/mergeCsqttDebugNativeLibs/out/lib").get().asFile
            val expected=listOf("arm64-v8a","armeabi-v7a","x86_64").flatMap{abi->listOf("$abi/libqwdtt.so","$abi/libcsqtt_transport.so")}.toSet()
            val actual=root.walkTopDown().filter{it.isFile&&it.extension=="so"}.map{it.relativeTo(root).invariantSeparatorsPath}.toSet()
            require(actual==expected){"Legacy CSQTT must contain exactly one paired wrapper/transport per ABI, never2.5"}
            expected.forEach{name->require(MessageDigest.getInstance("SHA-256").digest(root.resolve(name).readBytes()).contentEquals(MessageDigest.getInstance("SHA-256").digest(requireNotNull(csqttLegacyStage).resolve(name).readBytes())))}
            val notices=layout.buildDirectory.dir("generated/csqtt-legacy-assets/licenses").get().asFile
            listOf("CSQTT-LICENSE","qwdtt-LICENSE").forEach{name->require(notices.resolve(name).readBytes().contentEquals(requireNotNull(csqttLegacyStage).resolve("licenses/$name").readBytes()))}
            val manifests=layout.buildDirectory.dir("intermediates").get().asFile.walkTopDown().filter{it.isFile&&it.name=="AndroidManifest.xml"&&it.invariantSeparatorsPath.contains("csqttDebug")}.toList()
            require(manifests.any{it.readText().let{text->text.contains("org.mcrf.engines.csqtt")&&text.contains("org.mcrf.engines.csqtt_captcha_ids")&&text.contains("android:value=\"legacy\"")}}){"Legacy exact-waiter metadata missing"}
            println("CSQTT_LEGACY_CANDIDATE_VERIFIED: paired6native; threeABI; legacygeneration; originalnotices; noAPK/noexecution")
        }
    }
}
if(csqtt25Stage!=null&&csqtt25Gate){
    tasks.register("verifyCsqtt25Candidate"){
        dependsOn("mergeCsqtt25DebugNativeLibs","processCsqtt25DebugResources","mergeCsqtt25DebugAssets","prepareCsqtt25Notices")
        doLast{
            val root=layout.buildDirectory.dir("intermediates/merged_native_libs/csqtt25Debug/mergeCsqtt25DebugNativeLibs/out/lib").get().asFile
            val actual=root.walkTopDown().filter{it.isFile&&it.extension=="so"}.map{it.relativeTo(root).invariantSeparatorsPath}.toSet()
            val expected=csqtt25StagedAbis.flatMap {abi->csqtt25Libraries.map{"$abi/$it"}}.toSet()
            require(actual==expected){"New CSQTT package mixed legacy/unrelated native libraries or an unavailable ABI"}
            expected.forEach{name->
                val staged=(if(name.endsWith("/libcsqtt252_transport.so"))requireNotNull(csqtt25VersionsStage)else requireNotNull(csqtt25Stage)).resolve(name)
                require(MessageDigest.getInstance("SHA-256").digest(root.resolve(name).readBytes()).contentEquals(MessageDigest.getInstance("SHA-256").digest(staged.readBytes()))){"Merged native changed after frozen gate"}
            }
            val notices=layout.buildDirectory.dir("generated/csqtt25-assets/licenses").get().asFile
            listOf("CSQTT-LICENSE","qwdtt-LICENSE").forEach{name->require(notices.resolve(name).readBytes().contentEquals(requireNotNull(csqtt25Stage).resolve("licenses/$name").readBytes()))}
            val manifests=layout.buildDirectory.dir("intermediates").get().asFile.walkTopDown().filter{it.isFile&&it.name=="AndroidManifest.xml"&&it.invariantSeparatorsPath.contains("csqtt25Debug")}.toList()
            require(manifests.any{it.readText().let{text->text.contains("org.mcrf.engines.csqtt25")&&text.contains("org.mcrf.engines.csqtt_generation")&&text.contains("@string/mcrf_csqtt_generation")}}){"Dedicated generation manifest missing"}
            println("CSQTT25_CANDIDATE_VERIFIED: ABI=$csqtt25StagedAbis; exact-native-pairs; separatepackage; generation-string-resource; originalnotices; noAPK/noexecution")
        }
    }
}
