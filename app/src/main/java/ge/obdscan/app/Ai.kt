package ge.obdscan.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** AI მრჩეველი: აპი ესაუბრება მხოლოდ შენს სერვერს (server/ai.php), API გასაღები აპში არ ინახება. */
object Ai {
    /** შენი სერვერის მისამართი, მაგ. "https://example.ge/obd-api/ai.php". ცარიელი = AI გამორთულია. */
    const val ENDPOINT = ""
    /** უნდა ემთხვეოდეს server/config.php-ის app_token-ს. */
    const val APP_TOKEN = "change-me"

    class Result(val reply: String, val remaining: Int?)

    private fun deviceId(c: Context): String {
        val sp = c.getSharedPreferences("obd", Context.MODE_PRIVATE)
        return sp.getString("device", null)
            ?: UUID.randomUUID().toString().also { sp.edit().putString("device", it).apply() }
    }

    fun ask(c: Context, messages: List<Pair<String, String>>, codes: List<Dtc>, live: Map<String, String>): Result {
        val body = JSONObject()
            .put("device", deviceId(c))
            .put("codes", JSONArray().also { a -> codes.forEach { a.put(JSONObject().put("code", it.code).put("title", it.title)) } })
            .put("live", JSONObject(live))
            .put("messages", JSONArray().also { a ->
                messages.takeLast(9).forEach { a.put(JSONObject().put("role", it.first).put("content", it.second)) }
            })
        val code: Int
        val txt: String
        try {
            val con = URL(ENDPOINT).openConnection() as HttpURLConnection
            try {
                con.requestMethod = "POST"
                con.connectTimeout = 15000
                con.readTimeout = 70000
                con.doOutput = true
                con.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                con.setRequestProperty("X-App-Token", APP_TOKEN)
                con.outputStream.use { it.write(body.toString().toByteArray()) }
                code = con.responseCode
                txt = (if (code in 200..299) con.inputStream else con.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            } finally { con.disconnect() }
        } catch (e: IOException) {
            throw Exception("AI მრჩეველთან დაკავშირება ვერ მოხერხდა. შეამოწმე ინტერნეტი.")
        }
        val j = try { JSONObject(txt) } catch (_: Exception) { JSONObject() }
        if (code !in 200..299 || !j.has("reply"))
            throw Exception(j.optString("error").ifEmpty { "AI მრჩეველი დროებით მიუწვდომელია ($code)" })
        return Result(j.getString("reply"), if (j.has("remaining")) j.getInt("remaining") else null)
    }
}
