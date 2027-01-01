package app.mediacollector.android

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.webkit.*
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import app.mediacollector.android.engine.Passport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class BiliLoginActivity : ComponentActivity() {
    private lateinit var page: WebView
    private var bridge: WebMessagePort? = null
    private val origin = "https://appassets.androidplatform.net"
    private val home = "$origin/index.html"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = WebView(this)
        val container = FrameLayout(this)
        container.addView(page)
        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
        setContentView(container)
        page.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        page.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.isForMainFrame || request.url.scheme != "https"

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url
                val host = url.host.orEmpty()
                if (url.scheme == "https" && (host.endsWith(".geetest.com") || host.endsWith(".geevisit.com")))
                    return null
                val file = url.path.orEmpty().removePrefix("/")
                if (url.scheme != "https" || host != "appassets.androidplatform.net" ||
                    file !in setOf("index.html", "login.css", "login.js", "check.html", "check.js",
                        "qrcode.js", "jsencrypt.min.js")) return WebResourceResponse("text/plain", "utf-8", null)
                val type = when (file.substringAfterLast('.')) {
                    "css" -> "text/css"
                    "js" -> "application/javascript"
                    else -> "text/html"
                }
                return WebResourceResponse(type, "utf-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store"), assets.open(file))
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (url != home || view.url != home || bridge != null) return
                val ports = view.createWebMessageChannel()
                bridge = ports[0]
                ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage) {
                        val msg = runCatching { JSONObject(message.data.orEmpty()) }.getOrNull() ?: return
                        val action = msg.optString("action")
                        val fields = msg.optJSONObject("fields") ?: return
                        val id = msg.optInt("id")
                        lifecycleScope.launch {
                            val response = withContext(Dispatchers.IO) { Passport.call(action, fields) }
                            if (isFinishing || isDestroyed) return@launch
                            val session = response.remove("session") as? String
                            if (session != null) {
                                val jar = CookieManager.getInstance()
                                jar.setCookie("https://passport.bilibili.com/",
                                    "SESSDATA=$session; Domain=.bilibili.com; Path=/; Secure; HttpOnly; Max-Age=15552000") { saved ->
                                    if (isFinishing || isDestroyed) return@setCookie
                                    if (saved) {
                                        jar.flush()
                                        setResult(RESULT_OK)
                                        finish()
                                    } else reply(id, JSONObject().put("detail", "未能保存会话，请重试。"))
                                }
                            } else reply(id, response)
                        }
                    }
                })
                view.postWebMessage(WebMessage("collector", arrayOf(ports[1])), Uri.parse(origin))
            }
        }
        page.loadUrl(home)
    }

    private fun reply(id: Int, data: JSONObject) {
        bridge?.postMessage(WebMessage(JSONObject().put("id", id).put("result", data).toString()))
    }

    override fun onDestroy() {
        bridge?.close()
        bridge = null
        page.stopLoading()
        page.destroy()
        super.onDestroy()
    }
}
