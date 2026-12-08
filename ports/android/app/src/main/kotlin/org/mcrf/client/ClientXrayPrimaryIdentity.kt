package org.mcrf.client

/** Identity shared by the separately delivered Xray primary adapter and its future host worker. */
internal object ClientXrayPrimaryIdentity {
    const val PACKAGE = "org.mcrf.engines.xrayprimary"
    const val KIND = "xray-primary"
    const val FULL_PROFILE_METADATA="org.mcrf.engines.xray-primary.full-profile"
    const val FULL_PROFILE_CONTRACT="MCRF_XRAY_PRIMARY_FULL_PROFILE_V2"
    const val ENTRY = "$PACKAGE.XrayEngine"
    const val LIBRARY = "libxray_primary.so"
    const val DOH_METADATA = "org.mcrf.engines.xray-primary.doh"
    const val DOH_CONTRACT = "MCRF_XRAY_PRIMARY_DOH_WIRE_V1"
    const val WG_EXIT_METADATA = "org.mcrf.engines.xray-primary.wg-exit"
    const val WG_EXIT_CONTRACT = "MCRF_XRAY_PRIMARY_WG_EXIT_V1"
    const val TROJAN_METADATA = "org.mcrf.engines.xray-primary.trojan"
    const val TROJAN_CONTRACT = "MCRF_XRAY_PRIMARY_TROJAN_TCP_TLS_V1"
    const val VMESS_METADATA = "org.mcrf.engines.xray-primary.vmess"
    const val VMESS_CONTRACT = "MCRF_XRAY_PRIMARY_VMESS_AEAD_TCP_TLS_V1"
    const val FAKEDNS_METADATA = "org.mcrf.engines.xray-primary.fakedns"
    const val FAKEDNS_CONTRACT = "MCRF_XRAY_PRIMARY_FAKEDNS_INGRESS_V1"
    const val AWG_EXIT_METADATA = "org.mcrf.engines.xray-primary.awg-exit"
    const val AWG_EXIT_CONTRACT = "MCRF_XRAY_PRIMARY_AWG_EXIT_V1"
    const val ADDRESS_RULES_METADATA = "org.mcrf.engines.xray-primary.address-rules"
    const val ADDRESS_RULES_CONTRACT = "MCRF_XRAY_PRIMARY_ADDRESS_RULES_V5"
    const val ADDRESS_RULES_LEGACY_CONTRACT = "MCRF_XRAY_PRIMARY_ADDRESS_RULES_V4"
    const val AWG_RELAY_USER_PREFIX = "mcrf-xray-awg-v1:"
    const val SOURCE_REPOSITORY = "throneproj/xray-core"
    private val supportedAbis = setOf("arm64-v8a", "x86_64")
    private val sha256 = Regex("[0-9a-f]{64}")
    private val commit = Regex("[0-9a-f]{40}")

    fun assetName(abi: String): String? =
        if (abi in supportedAbis) "mcrf-engine-$KIND-$abi-release.apk" else null

    /** Values must come from a trusted module catalogue, never from the installed APK. */
    class Pin(
        val apkSha256: String,
        val versionCode: Long,
        val sourceCommit: String,
        val sourceSha256: String,
        abis: Set<String>,
    ) {
        val abis: Set<String> = java.util.Collections.unmodifiableSet(LinkedHashSet(abis))

        init {
            require(sha256.matches(apkSha256) && versionCode > 0 &&
                commit.matches(sourceCommit) && sha256.matches(sourceSha256) &&
                this.abis.isNotEmpty() && supportedAbis.containsAll(this.abis)) { "XRAY_PRIMARY_INVALID_PIN" }
        }
    }

    fun requireIdentity(
        pin: Pin,
        packageId: String,
        versionCode: Long,
        enabled: Boolean,
        split: Boolean,
        currentSigners: Set<String>,
        trustedSigners: Set<String>,
        readMetadata: (String) -> Any?,
    ) {
        EngineSignerPolicy.requireSame(currentSigners, trustedSigners)
        require(packageId == PACKAGE && versionCode == pin.versionCode && enabled && !split) {
            "XRAY_PRIMARY_PACKAGE_IDENTITY"
        }
        val metadata = EngineMetadata(readMetadata)
        require(metadata.requiredString("org.mcrf.engines.kind") == KIND &&
            metadata.requiredInt("org.mcrf.engines.primary-core") == 1 &&
            metadata.requiredInt("org.mcrf.engine.spi.version") == 1 &&
            metadata.requiredInt("org.mcrf.engine.core.api") == 1 &&
            metadata.requiredInt("org.mcrf.engines.core-api") == 1 &&
            metadata.requiredString("org.mcrf.engine.entry") == ENTRY &&
            metadata.requiredString("org.mcrf.engines.entry") == ENTRY &&
            metadata.requiredString("org.mcrf.engines.source.repository") == SOURCE_REPOSITORY &&
            metadata.requiredString("org.mcrf.engines.source.version") == pin.sourceCommit &&
            metadata.requiredString("org.mcrf.engines.source.sha256") == pin.sourceSha256) {
            "XRAY_PRIMARY_METADATA"
        }
        val declared = metadata.requiredString("org.mcrf.engine.abis").split(',')
        require(declared.size == pin.abis.size && declared.toSet() == pin.abis) { "XRAY_PRIMARY_ABI_METADATA" }
    }

    fun processAbi(pin: Pin, process64Bit: Boolean, architecture: String, systemAbis: List<String>): String {
        val abi = when (architecture) {
            "aarch64", "arm64" -> "arm64-v8a"
            "x86_64", "amd64" -> "x86_64"
            else -> ""
        }
        require(process64Bit && abi in pin.abis && abi in systemAbis) { "XRAY_PRIMARY_PROCESS_ABI" }
        return abi
    }

    fun requireArchiveNativeEntries(pin: Pin, entries: List<String>) {
        val libraries = pin.abis.map { "lib/$it/$LIBRARY" }.toSet()
        require(entries.size == libraries.size && entries.toSet() == libraries) { "XRAY_PRIMARY_ARCHIVE_ABIS" }
    }
}
