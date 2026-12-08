package org.mcrf.client

import android.app.Dialog
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** Isolated encrypted settings; never authorizes VK or starts a connection. */
object VkSettingsDeferredDeviceChecks {
    @JvmStatic fun run(test:Instrumentation,temporary:File):String {
        check(temporary.mkdir())
        val base=test.targetContext
        val context=object:ContextWrapper(base) {
            override fun getFilesDir()=temporary
            override fun getApplicationContext():Context=this
        }
        val store=AndroidDeployStore(context)
        val hashes=listOf("A".repeat(43),"B".repeat(43))
        val profile = JSONObject().put("type","qwdtt").put("name","Fixture").put("server","192.0.2.1")
            .put("server_port",56001).put("password","fixture-only-secret").put("hashes",JSONArray(hashes))
        val account = VkRelayAccount(store)
        check(!account.joinsExistingCall(profile.put("vk_auth","account"))) { "Imported option enabled account use" }
        account.setExistingCallConsent(profile,true)
        check(VkRelayAccount(store).joinsExistingCall(profile)) { "VK choice was not persisted" }
        check(!account.joinsExistingCall(JSONObject(profile.toString()).put("name","Other server"))) { "VK choice leaked into another profile" }
        check(!store.exportForEncryptedBackup().getJSONObject(AndroidDeployBackupSettings.VK_CALL_CONSENT)
            .toString().contains("fixture-only-secret")) { "VK consent stored a secret from the profile" }
        account.setExistingCallConsent(profile,false)
        check(!VkRelayAccount(store).joinsExistingCall(profile)) { "Switching back to anonymous was not persisted" }
        store.update("vkSettings"){it.put("manual",JSONArray(hashes))}
        val before=store.exportForEncryptedBackup().toString()
        val backend=AndroidDeployBackend(store)
        val activity=test.startActivitySync(Intent(base,MainActivity::class.java)
            .putExtra("test_no_prompts",true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun onMain(block:()->Unit) {
            val failure=AtomicReference<Throwable?>()
            test.runOnMainSync {try {block()}catch(error:Throwable){failure.set(error)}}
            failure.get()?.let {throw AssertionError("VK UI check failed",it)}
        }
        val startupDeadline=android.os.SystemClock.elapsedRealtime()+8000
        var ready=false
        while(!ready&&android.os.SystemClock.elapsedRealtime()<startupDeadline) {
            onMain {ready=!activity.working()}
            if(!ready)android.os.SystemClock.sleep(50)
        }
        check(ready){"Activity startup did not finish"}
        checkCallWebView(activity, ::onMain)
        test.waitForIdleSync()
        fun fields(view:View):Int=if(view is EditText)1 else if(view is ViewGroup)
            (0 until view.childCount).sumOf {fields(view.getChildAt(it))}else 0
        fun slots(view:View):VkCallSlots? {
            if(view is VkCallSlots)return view
            if(view is ViewGroup)for(i in 0 until view.childCount)slots(view.getChildAt(i))?.let {return it}
            return null
        }
        val locked=CountDownLatch(1)
        val release=CountDownLatch(1)
        val lockOwner=Thread {
            synchronized(ProfileStore.storageLock){locked.countDown();release.await(10,TimeUnit.SECONDS)}
        }
        var ui:AndroidDeployUi?=null
        var dialog:Dialog?=null
        lateinit var shell:View
        var deliveries=0
        try {
            // A busy encrypted store must not delay the first VK frame.
            lockOwner.start();check(locked.await(3,TimeUnit.SECONDS))
            val firstFrame=CountDownLatch(1)
            onMain {
                ui=AndroidDeployUi(activity,store,backend){}
                shell=ui!!.vkSettings {deliveries++}
                check(shell.findViewWithTag<LinearLayout>("vk-account-content").childCount==0)
                shell.viewTreeObserver.addOnDrawListener {firstFrame.countDown()}
                dialog=Dialog(activity).apply {setContentView(shell);show()}
            }
            check(firstFrame.await(3,TimeUnit.SECONDS)){"Storage blocked the first VK frame"}
            onMain {
                check(deliveries==0)
                check(shell.findViewWithTag<LinearLayout>("vk-account-content").childCount==0)
                dialog!!.dismiss();ui!!.detach()
            }
            release.countDown();lockOwner.join(3000)
            val drained=CountDownLatch(1)
            AndroidDeployIo.submit({Unit}){drained.countDown()}
            check(drained.await(5,TimeUnit.SECONDS))
            onMain {
                check(deliveries==0){"Detached page accepted a late callback"}
                check(shell.findViewWithTag<LinearLayout>("vk-calls-content").childCount==0)
            }
            val loaded=CountDownLatch(1)
            onMain {
                ui=AndroidDeployUi(activity,store,backend){}
                shell=ui!!.vkSettings {loaded.countDown()}
                dialog=Dialog(activity).apply {setContentView(shell);show()}
            }
            check(loaded.await(5,TimeUnit.SECONDS)){"VK settings did not finish loading"}
            onMain {
                check(shell.findViewWithTag<View>("vk-account-link")!=null)
                val editor=checkNotNull(slots(shell))
                check(editor.values==hashes);check(fields(editor)==0)
                editor.findViewWithTag<View>("manual-hashes-fold").performClick()
                check(fields(editor)==2);check(editor.values==hashes)
                editor.findViewWithTag<View>("manual-hashes-fold").performClick()
                check(editor.values==hashes)
            }
            check(before==store.exportForEncryptedBackup().toString()){"Opening VK modified persisted settings"}

            // The login activity already verifies and saves the real account before RESULT_OK.
            // Use an isolated encrypted fixture to exercise the existing page's return path.
            VkRelayAccount(store).link(VkRelayProtocol.Authorization("fixture-vk-login", "101", 1800))
            val updated=CountDownLatch(1)
            onMain {
                ui!!.vkLoginReturned()
                AndroidDeployIo.submit({ Unit }) { updated.countDown() }
            }
            check(updated.await(5,TimeUnit.SECONDS)) { "VK login result did not refresh the account panel" }
            onMain {
                val unlink=checkNotNull(shell.findViewWithTag<View>("vk-account-unlink"))
                val relink=checkNotNull(shell.findViewWithTag<View>("vk-account-relink"))
                check(unlink.parent===relink.parent)
                val unlinkLayout=unlink.layoutParams as android.widget.LinearLayout.LayoutParams
                check(unlinkLayout.topMargin>=8*activity.resources.displayMetrics.density-.5f) {
                    "VK account buttons require an 8 dp gap"
                }
                check(shell.findViewWithTag<View>("vk-account-link")==null)
                check(slots(shell)?.values==hashes)
                dialog!!.dismiss();ui!!.detach()

                var changes=0
                val lazy=VkCallSlots(activity,hashes,Int.MAX_VALUE){changes++}
                lazy.append(listOf("C".repeat(43)))
                check(fields(lazy)==0);check(lazy.values.size==3);check(changes==1)
                lazy.findViewWithTag<View>("manual-hashes-fold").performClick()
                check(fields(lazy)==3);check(changes==1)
                val bulk=VkCallSlots(activity,(1..600).map {it.toString().padStart(43,'A')},Int.MAX_VALUE){}
                check(fields(bulk)==0);check(bulk.values.size==600)
            }
            VkRelayAccount(store).unlink()
            checkImportRefresh(activity, store, ::onMain)
            return "PASS: VK settings and import update in place after login; stale callback rejected; first settings frame is nonblocking; lazy rows preserve calls; opening performs no writes.\n"
        }finally {
            release.countDown();lockOwner.join(3000)
            onMain {dialog?.dismiss();ui?.detach();activity.finish()}
            backend.close()
        }
    }

    private fun checkImportRefresh(
        activity: MainActivity,
        store: AndroidDeployStore,
        onMain: (() -> Unit) -> Unit
    ) {
        val firstRead = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondRead = CountDownLatch(1)
        val releaseSecond = CountDownLatch(1)
        val reads = AtomicInteger()
        val importer = EngineImportUi(activity) {
            val status = VkRelayAccount(store).status()
            when (reads.incrementAndGet()) {
                1 -> { firstRead.countDown(); check(releaseFirst.await(5, TimeUnit.SECONDS)) }
                2 -> { secondRead.countDown(); check(releaseSecond.await(5, TimeUnit.SECONDS)) }
            }
            status
        }
        val dialogField = EngineImportUi::class.java.getDeclaredField("dialog").apply { isAccessible = true }
        val entry = ServerImport.read("qwdtt://config?peer=example.invalid%3A56000&password=fixture-only&hashes=" +
            "A".repeat(43)).single()
        val pending = EngineImportUi.State(entry.original).apply {
            phase = "routing-choice"
            routingRequired = listOf(entry)
            vkImportCandidates = listOf(entry)
        }
        val ambiguous = ServerImport.read("csqtt://connect?v=2&host=fixture.invalid&peer=46000&password=fixture-only&hashes="+
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32){1})).single()
        pending.csqttRequired = listOf(ambiguous)
        pending.routingRequired = pending.routingRequired + ambiguous
        pending.vkImportCandidates = pending.vkImportCandidates + ambiguous
        lateinit var dialog: Dialog
        lateinit var label: TextView
        try {
            onMain { importer.attach(pending); dialog = dialogField.get(importer) as Dialog }
            check(firstRead.await(5, TimeUnit.SECONDS)) { "Import did not read the initial VK status" }
            VkRelayAccount(store).link(VkRelayProtocol.Authorization("fixture-vk-login", "101", 1800))
            onMain {
                label = checkNotNull(dialog.findViewWithTagFromDecor<TextView>("import-vk-account-status"))
                importer.vkLoginReturned()
            }
            releaseFirst.countDown()
            check(secondRead.await(5, TimeUnit.SECONDS)) { "Import did not refresh after VK login" }
            onMain {
                check(label.text == "Проверяем привязку VK…") { "Pre-login status overwrote the current import read" }
            }
            releaseSecond.countDown()
            val drained = CountDownLatch(1)
            AndroidDeployIo.submit({ Unit }) { drained.countDown() }
            check(drained.await(5, TimeUnit.SECONDS))
            onMain {
                check(dialog.isShowing && importer.state === pending && pending.phase == "routing-choice")
                check(label.text == "Аккаунт VK привязан")
                check(dialog.findViewWithTagFromDecor<TextView>("import-vk-account-link")?.text == "Сменить аккаунт VK")
                check(pending.csqttChoices[ambiguous.id] == CsqttGenerations.AUTO)
                check(pending.routingChoices[ambiguous.id] == "mcrf_first")
                val mode = checkNotNull(dialog.findViewWithTagFromDecor<android.widget.Spinner>("import-vk-anonymous"))
                check((0 until mode.count).map { mode.getItemAtPosition(it).toString() } == listOf("Анонимно","Через VK"))
                check(mode.selectedItemPosition == 0 && !pending.existingCallViaVk) { "A linked account enabled VK by default" }
                val selection = checkNotNull(mode.onItemSelectedListener)
                selection.onItemSelected(mode,null,1,1L)
                check(pending.existingCallViaVk && !pending.anonymousVk)
                selection.onItemSelected(mode,null,0,0L)
                check(!pending.existingCallViaVk && pending.anonymousVk)
            }
        } finally {
            releaseFirst.countDown()
            releaseSecond.countDown()
            onMain { (dialogField.get(importer) as? Dialog)?.dismiss() }
        }
    }

    private fun <T : View> Dialog.findViewWithTagFromDecor(tag: String): T? =
        window?.decorView?.findViewWithTag<T>(tag)

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun checkCallWebView(activity: MainActivity, onMain: (() -> Unit) -> Unit) {
        val hash = "fixture_call_1234567890"
        val page = "https://vk.ru/call/join/$hash"
        val answer = "https://vk.ru/mcrf-vk-fixture"
        val request = checkNotNull(VkCallTurnWire.Request.parse(
            "VK_AUTH_REQUIRED|$hash|0123456789abcdef0123456789abcdef",setOf(hash)))
        val result = CountDownLatch(1)
        var web: android.webkit.WebView? = null
        try {
            onMain {
                val origin = setOf("https://vk.ru")
                val browser = android.webkit.WebView(activity).also { web=it }
                browser.settings.javaScriptEnabled=true
                browser.webViewClient = object:android.webkit.WebViewClient(){
                    override fun shouldInterceptRequest(view:android.webkit.WebView, req:android.webkit.WebResourceRequest):android.webkit.WebResourceResponse {
                        val (type,body) = when(req.url.toString()){
                            page -> "text/html" to """<!doctype html><button onclick="fetch('/mcrf-vk-fixture')">Join call</button>"""
                            answer -> "application/json" to """{"response":{"turn_server":{"username":"fixture","credential":"fixture","urls":["turn:192.0.2.1:3478"]}}}"""
                            else -> "text/plain" to ""
                        }
                        return android.webkit.WebResourceResponse(type,"UTF-8",body.byteInputStream())
                    }
                }
                androidx.webkit.WebViewCompat.addWebMessageListener(browser,"McrfCallTurn",origin) {view,message,source,top,_->
                    if(top && source.toString()=="https://vk.ru" && request.credentials(view.url.orEmpty(),message.data.orEmpty())!=null)
                        result.countDown()
                }
                androidx.webkit.WebViewCompat.addDocumentStartJavaScript(browser,VkCallTurnWeb.script(hash),origin)
                val size=View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY)
                browser.measure(size,size);browser.layout(0,0,420,420)
                browser.loadUrl(page)
            }
            check(result.await(8,TimeUnit.SECONDS)) { "VK WebView did not return the mock TURN reply for the expected call" }
        } finally {
            onMain { web?.destroy() }
        }
    }
}
