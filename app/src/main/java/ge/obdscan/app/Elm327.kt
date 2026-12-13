package ge.obdscan.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import java.io.IOException
import java.util.UUID
import kotlin.random.Random

/** ტრანსპორტი ELM327 ადაპტერამდე: აგზავნის ბრძანებას და აბრუნებს პასუხს '>' სიმბოლომდე. */
interface ObdLink {
    fun cmd(c: String, timeoutMs: Long = 5000): String
    fun close()
}

class ObdException(msg: String) : Exception(msg)

class BtLink(private val sock: BluetoothSocket) : ObdLink {
    private val inp = sock.inputStream
    private val out = sock.outputStream

    override fun cmd(c: String, timeoutMs: Long): String {
        while (inp.available() > 0) inp.read()
        out.write((c + "\r").toByteArray())
        out.flush()
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (inp.available() > 0) {
                val b = inp.read()
                if (b < 0) break
                if (b == '>'.code) return sb.toString()
                sb.append(b.toChar())
            } else Thread.sleep(10)
        }
        throw IOException("სკანერი არ პასუხობს. შეამოწმე კავშირი და სცადე თავიდან.")
    }

    override fun close() { try { sock.close() } catch (_: Exception) {} }

    companion object {
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        @SuppressLint("MissingPermission")
        fun open(d: BluetoothDevice): BtLink {
            val s1 = d.createRfcommSocketToServiceRecord(SPP)
            try { s1.connect(); return BtLink(s1) } catch (_: IOException) { try { s1.close() } catch (_: Exception) {} }
            val s2 = d.createInsecureRfcommSocketToServiceRecord(SPP)
            try { s2.connect(); return BtLink(s2) } catch (_: IOException) {
                try { s2.close() } catch (_: Exception) {}
                throw IOException("სკანერთან დაკავშირება ვერ მოხერხდა. შეამოწმე, რომ სკანერი ჩასმულია და ანთება ჩართულია.")
            }
        }
    }
}

/** დემო რეჟიმი — სკანერის გარეშე ინტერფეისის სანახავად. */
class DemoLink : ObdLink {
    private var cleared = false
    private fun h(v: Int, bytes: Int) = v.toString(16).uppercase().padStart(bytes * 2, '0')
    override fun cmd(c: String, timeoutMs: Long): String {
        Thread.sleep(if (c == "03" || c == "07") 700 else 40)
        return when (c) {
            "ATRV" -> "12.6V"
            "ATDPN" -> "A6"
            "0100" -> "4100BE3FA813"
            "0101" -> if (cleared) "410100076500" else "410183076500"
            "03" -> if (cleared) "4300" else "4303030001710420"
            "07" -> if (cleared) "4700" else "47010128"
            "04" -> { cleared = true; "44" }
            "010C" -> "410C" + h((820 + Random.nextInt(60)) * 4, 2)
            "010D" -> "410D00"
            "0105" -> "4105" + h(88 + 40 + Random.nextInt(3), 1)
            "0104" -> "4104" + h(50 + Random.nextInt(8), 1)
            "010F" -> "410F" + h(31 + 40, 1)
            "0111" -> "4111" + h(38 + Random.nextInt(3), 1)
            "012F" -> "412F" + h(140, 1)
            "0106" -> "4106" + h(128 + 2 + Random.nextInt(3), 1)
            "0107" -> "4107" + h(128 + 10, 1)
            "010B" -> "410B" + h(34 + Random.nextInt(3), 1)
            else -> if (c.startsWith("AT")) "OK" else "NODATA"
        }
    }
    override fun close() {}
}

class Pid(val code: String, val name: String, val unit: String, val calc: (IntArray) -> Double, val decimals: Int = 0)

val PIDS = listOf(
    Pid("0C", "ძრავის ბრუნები", "ბრ/წთ", { (it[0] * 256 + it[1]) / 4.0 }),
    Pid("0D", "სიჩქარე", "კმ/სთ", { it[0].toDouble() }),
    Pid("05", "გამაგრილებელი სითხე", "°C", { it[0] - 40.0 }),
    Pid("04", "ძრავის დატვირთვა", "%", { it[0] * 100 / 255.0 }),
    Pid("0F", "შემავალი ჰაერი", "°C", { it[0] - 40.0 }),
    Pid("11", "დროსელის გახსნა", "%", { it[0] * 100 / 255.0 }),
    Pid("2F", "საწვავის დონე", "%", { it[0] * 100 / 255.0 }),
    Pid("06", "ნარევის კორექცია (მოკლე)", "%", { (it[0] - 128) * 100 / 128.0 }),
    Pid("07", "ნარევის კორექცია (გრძელი)", "%", { (it[0] - 128) * 100 / 128.0 }),
    Pid("0B", "კოლექტორის წნევა", "kPa", { it[0].toDouble() }),
)
const val VOLT = "აკუმულატორის ძაბვა"

class Obd(private val link: ObdLink) {
    private var can = true
    private val unsupported = HashSet<String>()

    private fun lines(raw: String): List<String> =
        raw.uppercase().split('\r', '\n').map { it.replace(" ", "").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("SEARCHING") && !it.startsWith("BUSINIT") }

    fun init() {
        link.cmd("ATZ", 6000)
        for (c in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATSP0")) link.cmd(c)
        val r = lines(link.cmd("0100", 20000))
        if (r.none { it.startsWith("4100") })
            throw ObdException("მანქანასთან კავშირი ვერ დამყარდა. ჩართე ანთება (ძრავის დაქოქვა არ არის აუცილებელი) და სცადე თავიდან.")
        val p = lines(link.cmd("ATDPN")).firstOrNull().orEmpty().removePrefix("A")
        can = p.isNotEmpty() && p[0] in "6789ABC"
    }

    /** mode: "03" აქტიური კოდები, "07" მოლოდინში მყოფი კოდები. */
    fun readDtcs(mode: String): List<String> {
        val ls = lines(link.cmd(mode, 8000))
        val resp = "4" + mode[1]
        val msgs = ArrayList<String>()
        if (ls.any { it.length > 1 && it[1] == ':' }) {
            // CAN მრავალკადრიანი პასუხი:  00A / 0:4304... / 1:....
            var cur: StringBuilder? = null
            var len = 0
            fun flush() { cur?.let { msgs += it.toString().take(len) }; cur = null }
            for (l in ls) {
                if (l.length > 1 && l[1] == ':') cur?.append(l.substring(2))
                else if (l.length <= 3 && l.all { it in "0123456789ABCDEF" }) { flush(); len = l.toInt(16) * 2; cur = StringBuilder() }
                else { flush(); msgs += l }
            }
            flush()
        } else msgs += ls
        val res = LinkedHashSet<String>()
        for (m in msgs) {
            if (!m.startsWith(resp)) continue
            var body = m.substring(2)
            if (can) body = body.drop(2) // CAN-ში პირველი ბაიტი კოდების რაოდენობაა
            body.chunked(4).filter { it.length == 4 && it != "0000" }.forEach { res += decode(it) }
        }
        return res.toList()
    }

    private fun decode(h: String): String {
        val n = h[0].digitToIntOrNull(16) ?: return "P$h"
        return "PCBU"[n shr 2].toString() + (n and 3) + h.substring(1)
    }

    fun clear(): Boolean = lines(link.cmd("04", 8000)).any { it.startsWith("44") }

    private fun pid(p: String): IntArray? {
        if (p in unsupported) return null
        val l = lines(link.cmd("01$p", 3000)).firstOrNull { it.startsWith("41$p") }
        if (l == null) { unsupported += p; return null }
        return try { l.substring(4).chunked(2).filter { it.length == 2 }.map { it.toInt(16) }.toIntArray() } catch (_: Exception) { null }
    }

    /** Check Engine ნათურის მდგომარეობა (null — მანქანა არ პასუხობს). */
    fun mil(): Boolean? = pid("01")?.let { it.isNotEmpty() && (it[0] and 0x80) != 0 }

    fun live(): Map<String, String> {
        val m = LinkedHashMap<String, String>()
        for (p in PIDS) {
            val b = pid(p.code) ?: continue
            try { m[p.name] = String.format("%.${p.decimals}f", p.calc(b)) } catch (_: Exception) {}
        }
        lines(link.cmd("ATRV")).firstOrNull()?.let { if (it.endsWith("V")) m[VOLT] = it.dropLast(1) }
        return m
    }

    fun close() = link.close()
}
