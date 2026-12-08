package org.mcrf.client

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject

/** Keeps the verified catalogue identity available offline across app and worker restarts. */
internal object ClientXrayPrimaryReceipt {
    private fun store(context: Context) =
        context.getSharedPreferences("xray-primary-receipts", Context.MODE_PRIVATE)

    fun remember(context: Context, asset: EnginePackage) {
        val pin = asset.xrayPrimaryPin()
        val abi = pin.abis.single()
        val value = JSONObject().put("apk", pin.apkSha256)
            .put("commit", pin.sourceCommit).put("source", pin.sourceSha256).put("abi", abi)
        check(store(context).edit().putString(pin.versionCode.toString(), value.toString()).commit()) {
            "XRAY_PRIMARY_RECEIPT_WRITE"
        }
    }

    fun pin(context: Context, version: Long): ClientXrayPrimaryIdentity.Pin {
        val encoded = store(context).getString(version.toString(), null)
            ?: throw SecurityException("Установите Xray из каталога MCRF для подтверждения пакета.")
        val value = JSONObject(encoded)
        return ClientXrayPrimaryIdentity.Pin(value.getString("apk"), version, value.getString("commit"),
            value.getString("source"), setOf(value.getString("abi")))
    }

    fun installedPin(context: Context): ClientXrayPrimaryIdentity.Pin {
        val version = installedVersion(context)
        return pin(context, version).also {
            require(ClientXrayPrimaryLoader.matchesInstalledReceipt(context, it)) { "XRAY_PRIMARY_INSTALLED_RECEIPT" }
        }
    }

    /** A UI status hint. The selection, install completion and worker verify APK bytes separately. */
    fun displayInfo(context:Context) = ClientXrayPrimaryLoader.installedMetadata(context,pin(context,installedVersion(context)))

    private fun installedVersion(context:Context) =
        context.packageManager.getPackageInfo(ClientXrayPrimaryIdentity.PACKAGE, 0).longVersionCode
}
