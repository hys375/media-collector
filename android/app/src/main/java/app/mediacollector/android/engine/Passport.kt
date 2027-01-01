package app.mediacollector.android.engine

import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

internal object Passport {
    private const val root = "https://passport.bilibili.com/x/passport-login/"
    private val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(12, TimeUnit.SECONDS).build()
    private val routes = mapOf(
        "qr" to "web/qrcode/generate", "poll" to "web/qrcode/poll",
        "captcha" to "captcha?source=main_web", "key" to "web/key",
        "send" to "web/sms/send", "sms" to "web/login/sms", "password" to "web/login"
    )

    private fun failure(message: String) = JSONObject().put("detail", message.take(160))

    fun call(action: String, fields: JSONObject): JSONObject {
        val endpoint = routes[action] ?: return failure("无法识别登录方式。")
        val query = if (action == "poll") "?qrcode_key=" +
            URLEncoder.encode(fields.optString("qrcode_key"), "UTF-8") else ""
        val request = Request.Builder().url(root + endpoint + query)
            .header("Origin", "https://www.bilibili.com")
            .header("Referer", "https://www.bilibili.com/")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
        if (action in setOf("send", "sms", "password")) {
            val body = FormBody.Builder().add("source", "main_web")
            if (action == "sms") body.add("keep", "true")
            if (action == "password") {
                if (!fields.optString("password").matches(Regex("[A-Za-z0-9+/]{170,1024}={0,2}")))
                    return failure("无法提交未加密的密码。")
                body.add("keep", "0")
            }
            fields.keys().forEach { key -> body.add(key, fields.optString(key)) }
            request.post(body.build())
        }
        return try {
            client.newCall(request.build()).execute().use { response ->
                if (!response.isSuccessful) return failure("B 站接口返回 HTTP ${response.code}，请稍后重试。")
                val doc = JSONObject(response.body!!.string())
                if (doc.optInt("code", -1) != 0) return failure(doc.optString("message", "登录失败，请重试。"))
                val data = doc.optJSONObject("data") ?: return failure("B 站返回数据异常。")
                if (action == "poll" && data.optInt("code", -1) != 0)
                    return JSONObject().put("code", data.optInt("code", -1))
                if (action in setOf("poll", "sms", "password")) {
                    val session = okhttp3.Cookie.parseAll(request.build().url, response.headers)
                        .firstOrNull { it.name == "SESSDATA" }?.value
                    if (session.isNullOrBlank() || data.optInt("status", 0) != 0)
                        return failure("账号需要额外安全验证或未返回会话，请改用扫码登录。")
                    return JSONObject().put("session", session)
                }
                val keys = when (action) {
                    "qr" -> listOf("url", "qrcode_key")
                    "captcha" -> listOf("token", "geetest", "type")
                    "key" -> listOf("hash", "key")
                    else -> listOf("captcha_key")
                }
                JSONObject().apply { keys.forEach { put(it, data.opt(it)) } }
            }
        } catch (_: Exception) {
            failure("无法连接 B 站账号接口，请检查网络后重试。")
        }
    }
}
