package org.mcrf.client

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** Reuses the app's VK login cookie jar. No cookie crosses into the native process. */
internal class VkCallTurnWeb(
    private val context: Context,
    private val request: VkCallTurnWire.Request,
    private val isCurrent: () -> Boolean,
    private val deliver: (ByteArray?, Boolean) -> Unit,
) {
    private var browser: WebView? = null
    private var finished = false
    private var callPage: String? = null
    private var mainFrameUrl: String? = null
    private var visitedLogin = false
    private var returnedFromLogin = false
    private val main = Handler(Looper.getMainLooper())
    private val checkLoginPage = Runnable {
        if (VkRelayWebLogin.requiresBrowserLogin(browser?.url.orEmpty())) {
            reject(VkCallTurnSession.LOGIN_REQUIRED, loginRequired = true)
        }
    }
    private val timeout = Runnable {
        if (VkRelayWebLogin.requiresBrowserLogin(browser?.url.orEmpty())) checkLoginPage.run()
        else reject("истекло время ожидания данных звонка")
    }

    private fun allowsNavigation(url: String): Boolean =
        VkCallTurnWire.matchesPage(url, request.hash) || VkRelayWebLogin.requiresBrowserLogin(url)

    @SuppressLint("SetJavaScriptEnabled")
    fun start() = main.post {
        if (finished) return@post
        if (!isCurrent()) {
            reject("изменилась сессия VK")
            return@post
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            reject("системный WebView не поддерживает вход в звонок")
            return@post
        }
        try {
            val view = WebView(context).also { browser = it }
            view.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                userAgentString = VkRelayWebLogin.browserAgent(userAgentString)
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun onConsoleMessage(message: android.webkit.ConsoleMessage) = true
            }
            view.webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    mainFrameUrl = url
                    main.removeCallbacks(checkLoginPage)
                    if (VkRelayWebLogin.requiresBrowserLogin(url)) visitedLogin = true
                    if (!allowsNavigation(url)) {
                        view.stopLoading()
                        main.post { rejectNavigation(url) }
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    // Give VK ID time to resume an existing session and redirect back on its own.
                    if (!finished && view.url == url && VkRelayWebLogin.requiresBrowserLogin(url)) {
                        main.removeCallbacks(checkLoginPage)
                        main.postDelayed(checkLoginPage, 3_000)
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView, navigation: WebResourceRequest): Boolean {
                    if (!navigation.isForMainFrame) return false
                    val url = navigation.url.toString()
                    // A server-side redirect can move on before onPageStarted is delivered.
                    if (VkRelayWebLogin.requiresBrowserLogin(url)) visitedLogin = true
                    val blocked = !allowsNavigation(url)
                    if (!blocked) mainFrameUrl = url
                    if (blocked) main.post { rejectNavigation(url) }
                    return blocked
                }

                override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                    handler.cancel()
                    // A certificate failure can belong to a page resource. Reject that
                    // resource in all cases, but abort the call only for the main frame.
                    if (isMainFrameTlsFailure(error.url, mainFrameUrl)) {
                        main.post { reject("не прошла проверка TLS страницы звонка, код ${error.primaryError}") }
                    }
                }

                override fun onReceivedError(view: WebView, failed: WebResourceRequest, error: WebResourceError) {
                    if (failed.isForMainFrame) main.post { reject("WebView не загрузил звонок, код ${error.errorCode}") }
                }

                override fun onReceivedHttpError(view: WebView, failed: WebResourceRequest, error: WebResourceResponse) {
                    if (failed.isForMainFrame) main.post { reject("страница звонка вернула HTTP ${error.statusCode}") }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    main.post { reject("завершился процесс WebView") }
                    return true
                }
            }
            WebViewCompat.addWebMessageListener(view, "McrfCallTurn", origins) { source, message, origin, top, _ ->
                if (top && origin.toString().trimEnd('/') in origins && isCurrent()) {
                    val command = request.credentials(source.url.orEmpty(), message.data.orEmpty())
                    if (command != null) main.post { finish(command) }
                }
            }
            WebViewCompat.addDocumentStartJavaScript(view, script(request.hash), origins)
            val width = context.resources.displayMetrics.widthPixels.coerceIn(320, 1440)
            val height = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
            view.measure(height, height)
            view.layout(0, 0, width, width)
            main.postDelayed(timeout, 30_000)
            val candidates = listOf("https://m.vk.ru", "https://vk.ru", "https://m.vk.com", "https://vk.com")
                .map { "$it/call/join/${request.hash}" }
            val page = candidates.firstOrNull {
                VkRelayWebLogin.hasBrowserSession(CookieManager.getInstance().getCookie(it))
            }
            if (page == null) {
                reject(VkCallTurnSession.LOGIN_REQUIRED, loginRequired = true)
                return@post
            }
            callPage = page
            BsStartupTimeline.BROWSER_LOAD.mark()
            mainFrameUrl = page
            view.loadUrl(page)
        } catch (error: RuntimeException) {
            reject("не удалось открыть WebView (${error.javaClass.simpleName})")
        }
    }

    fun cancel() = main.post { finish(null) }

    private fun rejectNavigation(url: String) {
        if (finished || !isCurrent()) return
        val page = callPage
        if (visitedLogin && VkRelayWebLogin.isWebsite(url)) {
            // Some VK ID returns land on the VK website instead of the original call.
            if (!returnedFromLogin && page != null &&
                VkRelayWebLogin.hasBrowserSession(CookieManager.getInstance().getCookie(page))) {
                returnedFromLogin = true
                mainFrameUrl = page
                browser?.loadUrl(page)
            } else {
                reject(VkCallTurnSession.LOGIN_REQUIRED, loginRequired = true)
            }
            return
        }
        val location = android.net.Uri.parse(url)
        val host = location.host.orEmpty()
        if (VkRelayWebLogin.requiresBrowserLogin(url)) {
            reject(VkCallTurnSession.LOGIN_REQUIRED, loginRequired = true)
            return
        }
        val destination = when (host) {
            "vk.ru", "m.vk.ru", "id.vk.ru", "login.vk.ru", "calls.vk.ru",
            "vk.com", "m.vk.com", "id.vk.com", "login.vk.com", "calls.vk.com", "vkvideo.ru" -> host
            else -> "другой домен"
        }
        val route = location.pathSegments.take(5).joinToString("/") { part ->
            when {
                part == request.hash -> "{звонок}"
                part in setOf("call", "calls", "join", "login", "authorize", "oauth", "oauth2", "id", "away", "connect") -> part
                else -> "…"
            }
        }
        val trailingSlash = if (location.encodedPath?.endsWith("/") == true && route.isNotEmpty()) "/" else ""
        reject("VK перенаправил страницу звонка ($destination/$route$trailingSlash)")
    }

    private fun reject(reason: String, loginRequired: Boolean = false) {
        if (!finished && isCurrent()) ClientEvents.record(context, "VK Turn", reason)
        finish(null, loginRequired)
    }

    private fun finish(result: ByteArray?, loginRequired: Boolean = false) {
        try {
            if (finished) return
            finished = true
            main.removeCallbacks(timeout)
            main.removeCallbacks(checkLoginPage)
            val reply = result?.takeIf { isCurrent() && VkCallTurnWire.matchesPage(browser?.url.orEmpty(), request.hash) }
            if (reply != null) BsStartupTimeline.BROWSER_TURN_REPLY.mark()
            browser?.apply {
                stopLoading()
                webChromeClient = null
                webViewClient = WebViewClient()
                destroy()
            }
            browser = null
            deliver(reply, loginRequired)
        } finally {
            result?.fill(0)
        }
    }

    internal companion object {
        internal fun isMainFrameTlsFailure(failedUrl: String?, mainFrameUrl: String?): Boolean =
            !failedUrl.isNullOrBlank() && !mainFrameUrl.isNullOrBlank() &&
                failedUrl.substringBefore('#') == mainFrameUrl.substringBefore('#')


        private val origins = setOf("https://vk.ru", "https://m.vk.ru", "https://vk.com", "https://m.vk.com")

        fun script(hash: String) = """
            (() => {
                if (window !== window.top || location.pathname !== "/call/join/" + ${JSONObject.quote(hash)}) return;
                function read(url, data) {
                    try {
                        const address = new URL(url, location.href);
                        if (address.protocol !== 'https:' || !['vk.ru', 'vk.com', 'm.vk.ru', 'm.vk.com',
                            'api.vk.ru', 'api.vk.com', 'calls.okcdn.ru'].includes(address.hostname)) return;
                        if (typeof data === 'string') {
                            if (data.length > 262144) return;
                            data = JSON.parse(data);
                        }
                        const turn = data?.turn_server || data?.response?.turn_server;
                        if (turn && typeof turn.username === 'string' && typeof turn.credential === 'string' &&
                            Array.isArray(turn.urls)) {
                            McrfCallTurn.postMessage(JSON.stringify({
                                username: turn.username, credential: turn.credential, urls: turn.urls
                            }));
                        }
                    } catch (_) {}
                }
                const fetchOriginal = window.fetch;
                window.fetch = function (...args) {
                    return fetchOriginal.apply(this, args).then(response => {
                        if (response.headers.get('content-type')?.includes('json')) {
                            response.clone().text().then(text => read(response.url, text)).catch(() => {});
                        }
                        return response;
                    });
                };
                const sendOriginal = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.send = function (...args) {
                    this.addEventListener('load', () => {
                        if (this.responseType === '' || this.responseType === 'text' || this.responseType === 'json') {
                            read(this.responseURL, this.response);
                        }
                    }, { once: true });
                    return sendOriginal.apply(this, args);
                };
                const joinLabels = new Set(['присоединиться', 'присоединиться к звонку', 'войти в звонок',
                    'подключиться к звонку', 'join call', 'join the call', 'join']);
                const browserLabels = new Set(['продолжить в браузере', 'continue in browser',
                    'присоединиться к звонку через браузер', 'join call in browser']);
                let browserSelected = false;
                function join() {
                    for (const button of document.querySelectorAll('button, [role="button"]')) {
                        const label = (button.innerText || button.getAttribute('aria-label') || '')
                            .trim().toLowerCase().replace(/\s+/g, ' ');
                        if (button.disabled || !button.getClientRects().length) continue;
                        if (!browserSelected && browserLabels.has(label)) {
                            browserSelected = true;
                            button.click();
                            return false;
                        }
                        if (joinLabels.has(label)) {
                            button.click();
                            return true;
                        }
                    }
                    return false;
                }
                let attempts = 0;
                const wait = setInterval(() => {
                    if (join() || ++attempts >= 50) clearInterval(wait);
                }, 400);
            })();
        """.trimIndent()
    }
}
