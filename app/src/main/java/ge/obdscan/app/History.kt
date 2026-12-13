package ge.obdscan.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Scan(val time: Long, val codes: List<String>)

object History {
    private const val KEY = "scans"
    private fun sp(c: Context) = c.getSharedPreferences("obd", Context.MODE_PRIVATE)

    fun load(c: Context): List<Scan> = try {
        val a = JSONArray(sp(c).getString(KEY, "[]"))
        List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val cs = o.getJSONArray("c")
            Scan(o.getLong("t"), List(cs.length()) { cs.getString(it) })
        }
    } catch (_: Exception) { emptyList() }

    fun add(c: Context, codes: List<String>): List<Scan> {
        val l = (listOf(Scan(System.currentTimeMillis(), codes)) + load(c)).take(100)
        val a = JSONArray()
        l.forEach { a.put(JSONObject().put("t", it.time).put("c", JSONArray(it.codes))) }
        sp(c).edit().putString(KEY, a.toString()).apply()
        return l
    }

    fun clear(c: Context): List<Scan> { sp(c).edit().remove(KEY).apply(); return emptyList() }
}
