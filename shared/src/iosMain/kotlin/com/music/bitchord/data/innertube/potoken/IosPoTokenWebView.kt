package com.music.bitchord.data.innertube.potoken

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.currentTimeMillis
import com.music.bitchord.data.platformHttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import platform.CoreGraphics.CGRectZero
import platform.Foundation.NSThread
import platform.Foundation.NSURL
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * BotGuard PoTokens minted in a hidden WKWebView: the phone's PoTokenWebView
 * with WebKit's message handlers in place of `addJavascriptInterface`. The page
 * ([PO_TOKEN_HTML]), the JavaScript, the jnn endpoints and the timeouts are the
 * phone's. Everything runs on the main thread.
 */
@OptIn(ExperimentalForeignApi::class)
class IosPoTokenWebView private constructor(
    private val continuation: Continuation<IosPoTokenWebView>,
) : PoTokenMinter {
    private val scope = MainScope()
    private val bridge = Bridge(this)
    /** Held here: a WKWebView keeps its navigation delegate weakly. */
    private val navigation = Navigation(this)
    private val webView: WKWebView
    private var initResumed = false
    private var closed = false
    private var expiresAtMs = Long.MAX_VALUE
    private var requestCounter = 0L
    private val poTokenContinuations = mutableMapOf<String, Continuation<String>>()
    private val exceptionHandler = CoroutineExceptionHandler { _, t -> onInitializationErrorCloseAndCancel(t) }

    override var isDead: Boolean = false
        private set

    override val isExpired: Boolean get() = currentTimeMillis() > expiresAtMs

    init {
        val configuration = WKWebViewConfiguration()
        configuration.userContentController.addScriptMessageHandler(bridge, HANDLER)
        configuration.userContentController.addUserScript(
            WKUserScript(
                source = BRIDGE_JS,
                injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                forMainFrameOnly = true,
            ),
        )
        webView = WKWebView(frame = CGRectZero.readValue(), configuration = configuration)
        webView.customUserAgent = USER_AGENT
        webView.navigationDelegate = navigation
    }

    /**
     * WebKit's content process died (memory pressure, a crash, the first launch's sandbox
     * set-up): the page and its minter are gone. Marked dead, so the generator makes a new one,
     * and whoever waits on it is answered now, not at a timeout.
     */
    private fun onProcessGone() {
        TrackLog.w(TAG, "the PoToken page's web process ended; a new one is made on the next request")
        isDead = true
        onInitializationErrorCloseAndCancel(PoTokenException("PoToken web process terminated"))
    }

    private fun loadHtmlAndObtainBotguard() {
        TrackLog.d(TAG, "loadHtmlAndObtainBotguard() called")
        val html = PO_TOKEN_HTML.replaceFirst("</script>", "\n$JS_INTERFACE.downloadAndRunBotguard()</script>")
        webView.loadHTMLString(html, baseURL = NSURL(string = "https://www.youtube.com"))
    }

    /** One call from the page: `[name, args…]`, all strings. */
    private fun onMessage(call: List<String>) {
        when (call.firstOrNull()) {
            "downloadAndRunBotguard" -> downloadAndRunBotguard()
            "onJsInitializationError" -> onInitializationErrorCloseAndCancel(buildExceptionForJsError(call.getOrElse(1) { "" }))
            "onRunBotguardResult" -> onRunBotguardResult(call.getOrElse(1) { "" })
            "onMinterCreated" -> onMinterCreated()
            "onObtainPoTokenError" -> popPoTokenContinuation(call.getOrElse(1) { "" })
                ?.resumeWithException(PoTokenException(call.getOrElse(2) { "" }))
            "onObtainPoTokenResult" -> onObtainPoTokenResult(call.getOrElse(1) { "" }, call.getOrElse(2) { "" })
            "log" -> TrackLog.d(TAG, "[JS] ${call.getOrElse(1) { "" }}")
        }
    }

    private fun downloadAndRunBotguard() {
        makeBotguardServiceRequest("https://www.youtube.com/api/jnn/v1/Create", "[ \"$REQUEST_KEY\" ]") { body ->
            val parsedChallengeData = parseChallengeData(body)
            evaluate(
                """try {
                    data = $parsedChallengeData
                    runBotGuard(data).then(function (result) {
                        this.webPoSignalOutput = result.webPoSignalOutput
                        $JS_INTERFACE.onRunBotguardResult(result.botguardResponse)
                    }, function (error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                    })
                } catch (error) {
                    $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                }""",
            )
        }
    }

    private fun onRunBotguardResult(botguardResponse: String) {
        makeBotguardServiceRequest(
            "https://www.youtube.com/api/jnn/v1/GenerateIT",
            "[ \"$REQUEST_KEY\", \"$botguardResponse\" ]",
        ) { body ->
            val (integrityToken, expirationTimeInSeconds) = try {
                parseIntegrityTokenData(body)
            } catch (e: Exception) {
                onInitializationErrorCloseAndCancel(PoTokenException("parseIntegrityTokenData failed: ${e.message}"))
                return@makeBotguardServiceRequest
            }
            // Ten minutes early, as the phone does.
            expiresAtMs = currentTimeMillis() + expirationTimeInSeconds * 1000 - 10 * 60 * 1000
            evaluate(
                """try {
                    this.integrityToken = $integrityToken
                    createPoTokenMinter(webPoSignalOutput, integrityToken).then(function() {
                        $JS_INTERFACE.onMinterCreated()
                    }).catch(function(error) {
                        $JS_INTERFACE.onJsInitializationError(error + "\n" + (error.stack || ''))
                    })
                } catch (error) {
                    $JS_INTERFACE.onJsInitializationError(error + "\n" + error.stack)
                }""",
            )
        }
    }

    private fun onMinterCreated() {
        TrackLog.d(TAG, "poToken minter created, initialization complete")
        if (!initResumed) {
            initResumed = true
            continuation.resume(this)
        }
    }

    override suspend fun generatePoToken(identifier: String): String {
        if (isDead || closed) throw PoTokenException("PoToken WebView is dead/closed — instance must be recreated")
        val requestKey = withContext(Dispatchers.Main) { "$identifier#${++requestCounter}" }
        return try {
            withTimeout(GENERATE_TIMEOUT_MS) {
                withContext(Dispatchers.Main) {
                    suspendCancellableCoroutine { cont ->
                        poTokenContinuations[requestKey] = cont
                        // Cancellation can arrive on any thread; the map is only touched on main.
                        cont.invokeOnCancellation { onMain { popPoTokenContinuation(requestKey) } }
                        evaluate(
                            """(function() {
                                var requestKey = "$requestKey"
                                try {
                                    var u8Identifier = ${stringToU8(identifier)}
                                    obtainPoToken(u8Identifier).then(function(poTokenU8) {
                                        $JS_INTERFACE.onObtainPoTokenResult(requestKey, poTokenU8.join(","))
                                    }).catch(function(error) {
                                        $JS_INTERFACE.onObtainPoTokenError(requestKey, error + "\n" + (error.stack || ''))
                                    })
                                } catch (error) {
                                    $JS_INTERFACE.onObtainPoTokenError(requestKey, error + "\n" + error.stack)
                                }
                            })()""",
                        )
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            isDead = true
            withContext(NonCancellable + Dispatchers.Main) { popPoTokenContinuation(requestKey) }
            throw PoTokenException("poToken generation timed out after ${GENERATE_TIMEOUT_MS}ms")
        }
    }

    private fun onObtainPoTokenResult(requestKey: String, poTokenU8: String) {
        val cont = popPoTokenContinuation(requestKey) ?: return
        runCatching { u8ToBase64(poTokenU8) }
            .onSuccess { cont.resume(it) }
            .onFailure { cont.resumeWithException(it) }
    }

    private fun onMain(block: () -> Unit) {
        if (NSThread.isMainThread) block() else dispatch_async(dispatch_get_main_queue()) { block() }
    }

    private fun popPoTokenContinuation(key: String): Continuation<String>? = poTokenContinuations.remove(key)

    private fun evaluate(js: String) = webView.evaluateJavaScript(js, completionHandler = null)

    private fun makeBotguardServiceRequest(url: String, data: String, handleResponseBody: (String) -> Unit) {
        scope.launch(exceptionHandler) {
            val response = http.post(url) {
                header("User-Agent", USER_AGENT)
                header("Accept", "application/json")
                header("Content-Type", "application/json+protobuf")
                header("x-goog-api-key", GOOGLE_API_KEY)
                header("x-user-agent", "grpc-web-javascript/0.1")
                setBody(data)
            }
            val body = if (response.status.value == 200) response.bodyAsText() else null
            if (body.isNullOrEmpty()) {
                onInitializationErrorCloseAndCancel(
                    PoTokenException("Invalid botguard response (code=${response.status.value}, empty body)"),
                )
            } else {
                handleResponseBody(body)
            }
        }
    }

    private fun onInitializationErrorCloseAndCancel(error: Throwable) {
        close()
        if (!initResumed) {
            initResumed = true
            runCatching { continuation.resumeWithException(error) }
        }
    }

    /**
     * PoTokenGenerator closes from whatever dispatcher it is on; WebKit and
     * [poTokenContinuations] are main-thread only, so the work hops there.
     */
    override fun close() = onMain(::closeOnMain)

    private fun closeOnMain() {
        if (closed) return
        closed = true
        scope.cancel()
        val pending = poTokenContinuations.values.toList()
        poTokenContinuations.clear()
        pending.forEach { runCatching { it.resumeWithException(PoTokenException("PoToken WebView closed")) } }
        webView.configuration.userContentController.removeScriptMessageHandlerForName(HANDLER)
        webView.stopLoading()
    }

    private class Navigation(private val owner: IosPoTokenWebView) : NSObject(), WKNavigationDelegateProtocol {
        override fun webViewWebContentProcessDidTerminate(webView: WKWebView) = owner.onProcessGone()
    }

    /** WebKit's side of the bridge. Kept apart so the minter itself need not be an NSObject. */
    private class Bridge(private val owner: IosPoTokenWebView) : NSObject(), WKScriptMessageHandlerProtocol {
        override fun userContentController(
            userContentController: WKUserContentController,
            didReceiveScriptMessage: WKScriptMessage,
        ) {
            val call = (didReceiveScriptMessage.body as? List<*>)?.map { it?.toString().orEmpty() } ?: return
            owner.onMessage(call)
        }
    }

    companion object {
        private const val TAG = "PoTokenWebView"
        private const val HANDLER = "potoken"
        private const val JS_INTERFACE = "PoTokenWebView"
        private const val GOOGLE_API_KEY = BotGuardKeys.GOOGLE_API_KEY
        private const val REQUEST_KEY = BotGuardKeys.REQUEST_KEY
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
            "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3"
        private const val INIT_TIMEOUT_MS = 45_000L
        private const val GENERATE_TIMEOUT_MS = 15_000L

        private val http by lazy { platformHttpClient() }

        /** The phone's `PoTokenWebView` object, forwarding each call to [HANDLER] as `[name, args…]`. */
        private val BRIDGE_JS = """
            (function () {
              function post() { window.webkit.messageHandlers.$HANDLER.postMessage(Array.prototype.map.call(arguments, String)); }
              window.$JS_INTERFACE = {
                downloadAndRunBotguard: function () { post('downloadAndRunBotguard'); },
                onJsInitializationError: function (e) { post('onJsInitializationError', e); },
                onRunBotguardResult: function (r) { post('onRunBotguardResult', r); },
                onMinterCreated: function () { post('onMinterCreated'); },
                onObtainPoTokenError: function (k, e) { post('onObtainPoTokenError', k, e); },
                onObtainPoTokenResult: function (k, t) { post('onObtainPoTokenResult', k, t); }
              };
              var log = console.log;
              console.log = function () { post('log', Array.prototype.join.call(arguments, ' ')); log.apply(console, arguments); };
            })();
        """.trimIndent()

        /** A ready minter, or a [PoTokenException] after [INIT_TIMEOUT_MS]. */
        suspend fun create(): IosPoTokenWebView {
            var created: IosPoTokenWebView? = null
            try {
                return withTimeout(INIT_TIMEOUT_MS) {
                    withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine { cont ->
                            IosPoTokenWebView(cont).also { created = it }.loadHtmlAndObtainBotguard()
                        }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                closeQuietly(created)
                throw PoTokenException("PoTokenWebView init timed out after ${INIT_TIMEOUT_MS}ms")
            } catch (e: CancellationException) {
                closeQuietly(created)
                throw e
            }
        }

        private suspend fun closeQuietly(minter: IosPoTokenWebView?) {
            minter ?: return
            withContext(NonCancellable + Dispatchers.Main) {
                minter.initResumed = true
                minter.closeOnMain()
            }
        }
    }
}
