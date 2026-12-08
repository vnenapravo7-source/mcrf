package org.mcrf.client

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.webkit.SslErrorHandler
import android.net.http.SslError
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Bitmap
import android.webkit.WebResourceError
import android.webkit.WebResourceResponse

/** User-operated VK sign-in window. No JS bridge. */
class VkRelayLoginActivity : Activity() {
    companion object {
        internal const val SCOPED_EXISTING_CALLS="scoped-existing-vk-calls"
        internal const val REQUEST = 6118
        internal const val RETRY_CALL_LOGIN = "retry-vk-call-login"
    }
    private lateinit var web: WebView
    private lateinit var state: String
    private var oauthStarted=false
    private var autoLinkAttempted=false
    private var desktopLogin=false
    private var longLivedLogin=true
    private lateinit var callback: VkRelayCallback
    private lateinit var status: TextView
    private fun startAuthorization() {
        state=VkRelayProtocol.newState()
        autoLinkAttempted=true
        oauthStarted=true
        status.text="Подтвердите доступ на странице VK."
        web.loadUrl(VkRelayProtocol.authorizeUrl(state,longLivedLogin))
    }

    private fun intercept(url: String): Boolean {
        if(isFinishing||isDestroyed){callback.close();return true}
        if(oauthStarted&&longLivedLogin&&VkRelayProtocol.longAccessUnavailable(url,state)) {
            web.stopLoading();longLivedLogin=false;startAuthorization()
            status.text="VK не поддержал длительный доступ. Подтвердите обычный вход."
            return true
        }
        val result=callback.accept(url,state,oauthStarted)
        if(result==VkRelayCallback.Result.IGNORE) return false
        web.stopLoading()
        when(result) {
            VkRelayCallback.Result.REJECT -> status.text="VK не подтвердил привязку. Повторите вход и нажмите «Привязать»."
            VkRelayCallback.Result.SAVED -> { CookieManager.getInstance().flush();setResult(RESULT_OK);finish() }
            VkRelayCallback.Result.SAVE_FAILED -> status.text="Не удалось сохранить привязку VK. Повторите попытку."
            else -> Unit
        }
        return true
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        UserThemeColorsUi.configure(this)
        val theme=getSharedPreferences("MainActivity",MODE_PRIVATE).getString("theme","system")
        Loft.apply(theme=="dark"||theme=="system"&&resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK==android.content.res.Configuration.UI_MODE_NIGHT_YES)
        setTheme(if(Loft.dark)R.style.AppThemeDark else R.style.AppTheme)
        super.onCreate(savedInstanceState)
        val account=VkRelayAccount(AndroidDeployStore(this))
        val pendingCall=if(intent.getBooleanExtra(RETRY_CALL_LOGIN,false))
            VkCallBrowserService.pendingLogin(runCatching { account.callSessionOwner() }.getOrNull()) else null
        val callHash=pendingCall?.hash
        val firstPage=callHash?.let { "https://vk.ru/call/join/$it" } ?: VkRelayProtocol.LOGIN_URL
        // Authentication alone never grants unrelated server profiles access.
        callback=VkRelayCallback { auth ->
            val browser=VkBrowserSessionBinding.capture()
            account.link(auth,enableExistingCallDefault=false,browserProof=browser?.proof,browserExpires=browser?.expiresAt?:0)
            if(pendingCall!=null&&pendingCall.owner==auth.user)VkCallBrowserService.finishLogin(auth.user,pendingCall)
        }
        state=savedInstanceState?.getString("state") ?: VkRelayProtocol.newState()
        oauthStarted=savedInstanceState?.getBoolean("oauth") ?: false
        autoLinkAttempted=savedInstanceState?.getBoolean("autoLinkAttempted") ?: oauthStarted
        desktopLogin=savedInstanceState?.getBoolean("desktopLogin") ?: false
        longLivedLogin=savedInstanceState?.getBoolean("longLivedLogin",true) ?: true
        fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
        val layout=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(12),dp(8),dp(12),dp(8));background=Loft.rootBackground(this@VkRelayLoginActivity);tag="vk-login-layout" }
        val instruction=if(callHash==null) "Войдите в VK. Если привязка не начнётся сама, нажмите «Привязать»."
            else "Если VK попросит войти, завершите вход. MCRF закроет это окно автоматически."
        status=TextView(this).apply { text=instruction;setTextColor(Loft.INK);textSize=13f;includeFontPadding=false;tag="vk-login-status" }
        layout.addView(status,LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(8)})
        if(callHash==null) {
            val confirm=themedButton("Привязать").apply {
                minHeight=dp(48)
                tag="vk-login-link"
                setOnClickListener { startAuthorization() }
            }
            layout.addView(confirm,LinearLayout.LayoutParams(-1,-2).apply {bottomMargin=dp(10)})
        }
        web=WebView(this)
        val defaultAgent=web.settings.userAgentString
        web.settings.userAgentString=if(desktopLogin)VkRelayWebLogin.desktopAgent(defaultAgent)else VkRelayWebLogin.browserAgent(defaultAgent)
        web.settings.javaScriptEnabled=true;web.settings.domStorageEnabled=true
        if(callHash!=null) {
            web.settings.useWideViewPort=true
            web.settings.loadWithOverviewMode=true
        }
        web.settings.allowFileAccess=false;web.settings.allowContentAccess=false
        web.settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,true)
        web.webViewClient=object : WebViewClient() {
            private var callPageFailed=false
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url=request.url.toString()
                if(!request.isForMainFrame) return !VkRelayProtocol.trusted(url)
                if(intercept(url)) return true
                return !VkRelayProtocol.trusted(url)
            }
            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView,url: String): Boolean = intercept(url) || !VkRelayProtocol.trusted(url)
            override fun onPageStarted(view: WebView,url: String,favicon: Bitmap?) {
                callPageFailed=false
                intercept(url)
            }
            override fun doUpdateVisitedHistory(view: WebView,url: String,isReload: Boolean) { intercept(url) }
            override fun onPageFinished(view: WebView,url: String) {
                if(pendingCall!=null) {
                    if(!isFinishing && !callPageFailed && view.url==url && VkCallTurnWire.matchesPage(url,pendingCall.hash) &&
                        VkRelayWebLogin.hasBrowserSession(CookieManager.getInstance().getCookie(url))) {
                        CookieManager.getInstance().flush()
                        val proof=VkBrowserSessionBinding.current()
                        // A different browser account must confirm its identity through OAuth.
                        if(proof!=null&&proof==account.browserSessionProof()&&account.callSessionOwner()==pendingCall.owner) {
                            account.confirmBrowserSession(pendingCall.owner,proof)
                            if(VkCallBrowserService.finishLogin(pendingCall.owner,pendingCall)) {setResult(RESULT_OK);finish()}
                        }else if(!oauthStarted)startAuthorization()
                    }
                    return
                }
                if (intercept(url) || oauthStarted || autoLinkAttempted || view.url != url ||
                    !VkRelayWebLogin.isWebsite(url)) return
                if (VkRelayWebLogin.hasBrowserSession(CookieManager.getInstance().getCookie(url))) startAuthorization()
            }
            @Suppress("DEPRECATION")
            override fun onReceivedError(view: WebView,errorCode: Int,description: String?,failingUrl: String?) {
                callPageFailed=true
                if(!intercept(view.url.orEmpty())&&!intercept(failingUrl.orEmpty()))status.text="Не удалось открыть VK. Проверьте сеть или нажмите «Обновить»."
            }
            override fun onReceivedError(view: WebView,request: WebResourceRequest,error: WebResourceError) {
                if(request.isForMainFrame)callPageFailed=true
                if(request.isForMainFrame && !intercept(view.url.orEmpty())&&!intercept(request.url.toString()))status.text="Не удалось открыть VK. Проверьте сеть или нажмите «Обновить»."
            }
            override fun onReceivedHttpError(view: WebView,request: WebResourceRequest,errorResponse: WebResourceResponse) {
                if(request.isForMainFrame)callPageFailed=true
                if(request.isForMainFrame && !intercept(view.url.orEmpty())&&!intercept(request.url.toString()))status.text="VK временно недоступен. Нажмите «Обновить» или используйте «Назад»."
            }
            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                if(error.url==view.url)callPageFailed=true
                handler.cancel();status.text="Не удалось проверить сертификат VK. Небезопасная страница заблокирована."
            }
        }
        layout.addView(web,LinearLayout.LayoutParams(-1,0,1f))
        val actions=LinearLayout(this).apply {orientation=LinearLayout.HORIZONTAL;gravity=android.view.Gravity.CENTER_VERTICAL;isBaselineAligned=false;tag="vk-login-actions"}
        actions.addView(themedButton("Другой вход").apply {minHeight=dp(48);tag="vk-login-alternate";setOnClickListener {
            web.stopLoading();desktopLogin=!desktopLogin;state=VkRelayProtocol.newState();oauthStarted=false;autoLinkAttempted=true
            web.settings.userAgentString=if(desktopLogin)VkRelayWebLogin.desktopAgent(defaultAgent)else VkRelayWebLogin.browserAgent(defaultAgent)
            status.text=if(callHash==null) "${if(desktopLogin)"Полная"else"Мобильная"} версия VK · после входа нажмите «Привязать»." else instruction
            web.loadUrl(firstPage)
        }},LinearLayout.LayoutParams(0,-2,1f).apply {marginEnd=dp(4)})
        actions.addView(themedButton("Обновить").apply {minHeight=dp(48);tag="vk-login-reload";setOnClickListener {
            web.stopLoading();state=VkRelayProtocol.newState();oauthStarted=false;autoLinkAttempted=false
            status.text=instruction
            web.loadUrl(firstPage)
        }},LinearLayout.LayoutParams(0,-2,1f).apply {marginStart=dp(4)})
        layout.addView(actions,LinearLayout.LayoutParams(-1,-2).apply {topMargin=dp(10)})
        setContentView(layout)
        if(savedInstanceState==null || web.restoreState(savedInstanceState)==null) web.loadUrl(firstPage)
    }
    private fun themedButton(label:String)=StandardButtons.style(this,Button(this),label)
    override fun onSaveInstanceState(outState: Bundle) { outState.putString("state",state);outState.putBoolean("oauth",oauthStarted);outState.putBoolean("autoLinkAttempted",autoLinkAttempted);outState.putBoolean("desktopLogin",desktopLogin);outState.putBoolean("longLivedLogin",longLivedLogin);web.saveState(outState);super.onSaveInstanceState(outState) }
    override fun onDestroy() { if(::callback.isInitialized)callback.close();if(::web.isInitialized)web.destroy();super.onDestroy() }
}
