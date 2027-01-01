package app.mediacollector.android.engine

import android.content.Context
import android.webkit.CookieManager
import com.yausername.youtubedl_android.YoutubeDLRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.TimeUnit

internal object Bili {
    private const val passport = "https://passport.bilibili.com/"
    private const val api = "https://api.bilibili.com"
    private val client = OkHttpClient.Builder().followRedirects(false).callTimeout(6, TimeUnit.SECONDS).build()

    fun token(): String? = CookieManager.getInstance().getCookie("$api/")?.split(';')
        ?.map { it.trim() }?.firstOrNull { it.startsWith("SESSDATA=") }
        ?.substringAfter('=')?.takeIf { it.isNotEmpty() && it.all { c -> c in '!'..'~' && c != ';' } }

    fun logout(done: () -> Unit) {
        val jar = CookieManager.getInstance()
        // Expire Bilibili cookies only. Leave other WebView origins intact.
        val names = listOf(api, passport, "https://www.bilibili.com/").flatMap { url ->
            jar.getCookie(url).orEmpty().split(';').map { it.trim().substringBefore('=') }
        }.filter { it.matches(Regex("[A-Za-z0-9_.-]+")) }.toSet() + "SESSDATA"
        val tasks = names.flatMap { name ->
            listOf(api, passport, "https://www.bilibili.com/").flatMap { url ->
                listOf("", "; Domain=.bilibili.com").map { domain ->
                    url to "$name=; Max-Age=0; Path=/; Secure; HttpOnly$domain"
                }
            }
        }
        var remaining = tasks.size
        for ((url, value) in tasks) jar.setCookie(url, value) {
            if (--remaining == 0) {
                jar.flush()
                done()
            }
        }
    }

    fun isBili(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return host == "bilibili.com" || host.endsWith(".bilibili.com") || host == "b23.tv" || host == "bili2233.cn"
    }

    // Each yt-dlp process may write back the jar. Never share it between tasks.
    fun <T> execute(context: Context, url: String, args: YoutubeDLRequest, run: (YoutubeDLRequest) -> T): T {
        if (!isBili(url)) return run(args)
        val value = token() ?: return run(args)
        val file = File.createTempFile("bili-", ".cookies", context.cacheDir)
        try {
            file.writeText("# Netscape HTTP Cookie File\n.bilibili.com\tTRUE\t/\tTRUE\t0\tSESSDATA\t$value\n")
            return run(args.addOption("--cookies", file.absolutePath))
        } finally {
            file.delete()
        }
    }

    private fun query(path: String): JSONObject? = runCatching {
        val req = Request.Builder().url(api + path).header("Referer", "https://www.bilibili.com/")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
        token()?.let { req.header("Cookie", "SESSDATA=$it") }
        client.newCall(req.build()).execute().use { response ->
            if (!response.isSuccessful) null else JSONObject(response.body!!.string())
        }
    }.getOrNull()

    fun account(): String {
        if (token() == null) return "未登录"
        val doc = query("/x/web-interface/nav") ?: return "暂时无法验证登录状态"
        val data = doc.optJSONObject("data")
        if (doc.optInt("code") == -101) return "登录已失效，请重新登录"
        if (data?.optBoolean("isLogin") != true) return "暂时无法验证登录状态"
        return data.optString("uname") + if (data.optInt("vipStatus") == 1) " · 大会员" else " · 已登录"
    }

    fun access(url: String): String {
        if (!isBili(url)) return ""
        val path = URI(url).path.orEmpty()
        val id = Regex("/video/(BV[a-zA-Z0-9]+|av[0-9]+)").find(path)?.groupValues?.get(1)
        if (id != null) {
            val key = if (id.startsWith("BV")) "bvid=$id" else "aid=" + id.drop(2)
            val data = query("/x/web-interface/view?$key")?.optJSONObject("data")
            if (data?.optBoolean("is_upower_exclusive") == true || data?.optInt("is_upower_exclusive") == 1) return "充电专属"
        }
        val ep = Regex("/play/ep([0-9]+)").find(path)?.groupValues?.get(1) ?: return ""
        val list = query("/pgc/view/web/season?ep_id=$ep")?.optJSONObject("result")?.optJSONArray("episodes") ?: return ""
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (item.optString("id") == ep && ("会员" in item.optString("badge") || item.optInt("status") == 13)) return "大会员专享"
        }
        return ""
    }
}
