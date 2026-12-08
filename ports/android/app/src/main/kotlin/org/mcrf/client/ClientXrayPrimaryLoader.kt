package org.mcrf.client

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import dalvik.system.PathClassLoader
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.mcrf.engine.spi.v1.Engine
import org.mcrf.engine.spi.v1.Platform

/** Staged API for a fresh primary worker holding the module usage lease. */
internal object ClientXrayPrimaryLoader {
    @Suppress("DEPRECATION") // Bundle.get preserves the raw metadata type for validation.
    private fun checkIdentity(context: Context, info: PackageInfo,
                              pin: ClientXrayPrimaryIdentity.Pin): PackageInfo {
        val app = requireNotNull(info.applicationInfo)
        val metadata = requireNotNull(app.metaData)
        EngineArchivePolicy.requireDeviceSdk(app.minSdkVersion, Build.VERSION.SDK_INT)
        ClientXrayPrimaryIdentity.requireIdentity(
            pin, info.packageName, info.longVersionCode, app.enabled, !app.splitSourceDirs.isNullOrEmpty(),
            signers(info), signers(context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)),
            metadata::get,
        )
        return info
    }

    fun verifyArchive(context: Context, file: File, pin: ClientXrayPrimaryIdentity.Pin) {
        val abi = currentAbi(pin)
        val info = requireNotNull(context.packageManager.getPackageArchiveInfo(file.absolutePath, inspectionFlags))
        checkIdentity(context, info, pin)
        checkArchive(file, pin, abi)
    }

    fun matchesInstalledReceipt(context: Context, pin: ClientXrayPrimaryIdentity.Pin): Boolean = runCatching {
        val info = checkInstalledIdentity(context, pin)
        val app = requireNotNull(info.applicationInfo)
        checkArchive(File(app.sourceDir).canonicalFile, pin, currentAbi(pin))
    }.isSuccess

    fun installedMetadata(context:Context,pin:ClientXrayPrimaryIdentity.Pin):android.content.pm.ApplicationInfo {
        currentAbi(pin)
        return requireNotNull(checkInstalledIdentity(context,pin).applicationInfo)
    }

    private val inspectionFlags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA

    private fun checkInstalledIdentity(context: Context, pin: ClientXrayPrimaryIdentity.Pin) =
        checkIdentity(context, context.packageManager.getPackageInfo(ClientXrayPrimaryIdentity.PACKAGE, inspectionFlags), pin)

    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners
            ?.map { EngineSignerPolicy.certificateIdentity(it.toByteArray()) }?.toSet().orEmpty()

    private fun currentAbi(pin: ClientXrayPrimaryIdentity.Pin) = ClientXrayPrimaryIdentity.processAbi(
        pin, Process.is64Bit(), System.getProperty("os.arch").orEmpty(), Build.SUPPORTED_64_BIT_ABIS.toList(),
    )

    fun load(context: Context, pin: ClientXrayPrimaryIdentity.Pin): Engine {
        val before = checkInstalledIdentity(context, pin)

        val app = requireNotNull(before.applicationInfo)
        val apk = File(app.sourceDir).canonicalFile
        val native = checkArchive(apk, pin, currentAbi(pin))
        val directory = File(requireNotNull(app.nativeLibraryDir)).canonicalFile
        val library = File(directory, ClientXrayPrimaryIdentity.LIBRARY)
        require(library.isFile && library.canRead() && library.canonicalFile.parentFile == directory) {
            "XRAY_PRIMARY_EXTRACTED_ABI_REQUIRED"
        }
        require(native.size == library.length() && hash(library.inputStream()) == native.sha256) {
            "XRAY_PRIMARY_EXTRACTED_LIBRARY_HASH"
        }
        val parent = context.classLoader
        require(Engine::class.java.classLoader === parent && Platform::class.java.classLoader === parent) {
            "XRAY_PRIMARY_SPI_PARENT_IDENTITY"
        }
        val loader = PathClassLoader(apk.path, directory.path, parent)
        val moduleClasses = listOf("go.Seq", "Xrayprimary", "SocketOwner", "Session", "XrayEngine")
        val classes = moduleClasses.map { name ->
            val qualified = if (name == "go.Seq") name else "${ClientXrayPrimaryIdentity.PACKAGE}.$name"
            Class.forName(qualified, false, loader).also {
                require(it.classLoader === loader) { "XRAY_PRIMARY_RUNTIME_CLASSLOADER" }
            }
        }
        val entry = classes.last().asSubclass(Engine::class.java)
        val after = checkInstalledIdentity(context, pin)
        val afterApp = requireNotNull(after.applicationInfo)
        require(after.lastUpdateTime == before.lastUpdateTime && afterApp.sourceDir == app.sourceDir &&
            afterApp.nativeLibraryDir == app.nativeLibraryDir && hash(apk.inputStream()) == pin.apkSha256 &&
            library.canonicalFile.parentFile == directory && hash(library.inputStream()) == native.sha256) {
            "XRAY_PRIMARY_CHANGED_DURING_LOAD"
        }
        return entry.getConstructor(Context::class.java).newInstance(context.applicationContext)
    }

    private data class Native(val size: Long, val sha256: String)

    private fun checkArchive(apk: File, pin: ClientXrayPrimaryIdentity.Pin, abi: String): Native {
        require(apk.isFile && apk.canRead() && hash(apk.inputStream()) == pin.apkSha256) { "XRAY_PRIMARY_APK_HASH" }
        return ZipFile(apk).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory }.map { it.name }.toList()
            require(entries.size == entries.toSet().size && "classes.dex" in entries) { "XRAY_PRIMARY_APK_ENTRIES" }
            ClientXrayPrimaryIdentity.requireArchiveNativeEntries(pin, entries.filter { it.startsWith("lib/") })
            for (artifactAbi in pin.abis) {
                val entry = zip.getEntry("lib/$artifactAbi/${ClientXrayPrimaryIdentity.LIBRARY}")
                val header = ByteArray(64)
                DataInputStream(zip.getInputStream(entry)).use { it.readFully(header) }
                EngineArchivePolicy.requireElf(artifactAbi, header)
                require(header[16] == 3.toByte() && header[17] == 0.toByte()) { "XRAY_PRIMARY_LIBRARY_TYPE" }
            }
            val selected = zip.getEntry("lib/$abi/${ClientXrayPrimaryIdentity.LIBRARY}")
            Native(selected.size, hash(zip.getInputStream(selected)))
        }
    }

    private fun hash(input: InputStream): String = input.use { stream ->
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var size = stream.read(buffer)
        while (size >= 0) {
            require(size > 0) { "XRAY_PRIMARY_HASH_READ" }
            digest.update(buffer, 0, size)
            size = stream.read(buffer)
        }
        digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
