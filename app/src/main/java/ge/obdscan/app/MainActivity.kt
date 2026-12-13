package ge.obdscan.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val Bg = Color(0xFF07090D)
val CardC = Color(0xFF111722)
val Line = Color(0xFF1F2937)
val Acc = Color(0xFFFFB020)
val Green = Color(0xFF22E39A)
val Red = Color(0xFFFF5468)
val Mut = Color(0xFF93A0B4)
val Tx = Color(0xFFEEF2F7)

const val OFF = "სკანერი არ არის დაკავშირებული"

class Vm(private val ctx: Context, private val scope: CoroutineScope) {
    var connected by mutableStateOf(false)
    var demo by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var status by mutableStateOf(OFF)
    var error by mutableStateOf<String?>(null)
    var scanned by mutableStateOf(false)
    var codes by mutableStateOf(listOf<Dtc>())
    var pending by mutableStateOf(listOf<Dtc>())
    var mil by mutableStateOf<Boolean?>(null)
    val live = mutableStateMapOf<String, String>()
    var history by mutableStateOf(History.load(ctx))

    val chat = mutableStateListOf<Pair<String, String>>() // როლი ("user"/"assistant") და ტექსტი
    var aiBusy by mutableStateOf(false)
    var aiLeft by mutableStateOf<Int?>(null)

    fun ask(text: String) {
        val q = text.trim()
        if (q.isEmpty() || aiBusy) return
        chat += "user" to q
        aiBusy = true
        scope.launch {
            try {
                val msgs = chat.toList()
                val cs = codes + pending
                val lv = live.toMap()
                val r = withContext(Dispatchers.IO) { Ai.ask(ctx, msgs, cs, lv) }
                chat += "assistant" to r.reply
                aiLeft = r.remaining
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (chat.isNotEmpty()) chat.removeAt(chat.lastIndex)
                error = e.message ?: "AI მრჩეველთან კავშირი ვერ მოხერხდა"
            }
            aiBusy = false
        }
    }

    private var obd: Obd? = null
    private val lock = Mutex()

    private suspend fun <T> io(block: (Obd) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock { block(obd ?: throw IOException(OFF)) }
    }

    private fun drop() {
        obd?.close(); obd = null
        connected = false; demo = false; live.clear()
    }

    private fun run(label: String, block: suspend () -> Unit) {
        if (busy) return
        scope.launch {
            busy = true; status = label
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = e.message ?: "უცნობი შეცდომა"
                if (e is IOException) drop()
            }
            busy = false
            status = if (!connected) OFF else if (demo) "დემო რეჟიმი" else "დაკავშირებულია"
        }
    }

    /** dev == null ნიშნავს დემო რეჟიმს. */
    fun connect(dev: BluetoothDevice?) = run("კავშირი მყარდება…") {
        val o = withContext(Dispatchers.IO) {
            lock.withLock {
                obd?.close(); obd = null
                val link: ObdLink = if (dev == null) DemoLink() else BtLink.open(dev)
                val x = Obd(link)
                try { x.init() } catch (e: Exception) { link.close(); throw e }
                x
            }
        }
        obd = o; connected = true; demo = dev == null
        scanned = false; codes = emptyList(); pending = emptyList(); mil = null
    }

    fun disconnect() = run("კავშირი წყდება…") {
        withContext(Dispatchers.IO) { lock.withLock { obd?.close() } }
        obd = null; drop()
    }

    fun scan() = run("კოდების წაკითხვა…") {
        val r = io { Triple(it.readDtcs("03"), it.readDtcs("07"), it.mil()) }
        val pend = r.second.filter { it !in r.first }
        codes = r.first.map(DtcDb::lookup)
        pending = pend.map(DtcDb::lookup)
        mil = r.third
        scanned = true
        history = History.add(ctx, r.first + pend)
    }

    fun clearCodes() = run("კოდების წაშლა…") {
        if (io { it.clear() }) { codes = emptyList(); pending = emptyList(); mil = false }
        else error = "კოდების წაშლა ვერ მოხერხდა. ანთება უნდა იყოს ჩართული, ძრავა — გამორთული."
    }

    fun clearHistory() { history = History.clear(ctx) }

    suspend fun pollLive() {
        if (!connected || busy) return
        try { live.putAll(io { it.live() }) }
        catch (e: CancellationException) { throw e }
        catch (e: IOException) { error = e.message; drop(); status = OFF }
        catch (_: Exception) {}
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vm = Vm(applicationContext, lifecycleScope)
        setContent { App(vm) }
    }
}

@Composable
fun App(vm: Vm) {
    var tab by remember { mutableIntStateOf(0) }
    var pick by remember { mutableStateOf(false) }
    val scheme = darkColorScheme(
        primary = Acc, onPrimary = Color(0xFF1A1100), background = Bg, onBackground = Tx,
        surface = CardC, onSurface = Tx, surfaceVariant = CardC, onSurfaceVariant = Mut,
        secondaryContainer = Color(0xFF3A2A08), onSecondaryContainer = Acc, error = Red
    )
    MaterialTheme(colorScheme = scheme) {
        Scaffold(
            containerColor = Bg,
            bottomBar = {
                NavigationBar(containerColor = CardC) {
                    listOf("🔍" to "სკანირება", "📊" to "მონაცემები", "🤖" to "AI", "🕘" to "ისტორია").forEachIndexed { i, p ->
                        NavigationBarItem(
                            selected = tab == i, onClick = { tab = i },
                            icon = { Text(p.first, fontSize = 20.sp) }, label = { Text(p.second) }
                        )
                    }
                }
            }
        ) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().padding(16.dp)) {
                ConnCard(vm) { pick = true }
                Spacer(Modifier.height(14.dp))
                when (tab) {
                    0 -> ScanTab(vm)
                    1 -> LiveTab(vm) { vm.ask(it); tab = 2 }
                    2 -> AiTab(vm)
                    else -> HistoryTab(vm)
                }
            }
        }
        if (pick) DevicePicker(onClose = { pick = false }) { pick = false; vm.connect(it) }
        vm.error?.let { msg ->
            AlertDialog(
                onDismissRequest = { vm.error = null },
                confirmButton = { TextButton(onClick = { vm.error = null }) { Text("გასაგებია") } },
                title = { Text("შეცდომა") }, text = { Text(msg) }
            )
        }
    }
}

@Composable
fun Box2(modifier: Modifier = Modifier, border: Color = Line, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = CardC, shape = RoundedCornerShape(18.dp), border = androidx.compose.foundation.BorderStroke(1.dp, border), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun ConnCard(vm: Vm, onPick: () -> Unit) {
    Box2 {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(if (vm.connected) Green else Mut, CircleShape))
            Spacer(Modifier.width(10.dp))
            Text(vm.status, color = Tx, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            if (vm.busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else if (vm.connected) TextButton(onClick = { vm.disconnect() }) { Text("გათიშვა") }
            else Button(onClick = onPick) { Text("დაკავშირება") }
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun DevicePicker(onClose: () -> Unit, onPick: (BluetoothDevice?) -> Unit) {
    val ctx = LocalContext.current
    val need = Build.VERSION.SDK_INT >= 31
    var granted by remember {
        mutableStateOf(!need || ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.BLUETOOTH_CONNECT) }

    val adapter = remember { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter }
    val devices: List<BluetoothDevice> = if (granted && adapter != null && adapter.isEnabled)
        try { adapter.bondedDevices.toList() } catch (_: Exception) { emptyList() } else emptyList()

    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("დახურვა") } },
        title = { Text("აირჩიე სკანერი") },
        text = {
            Column {
                when {
                    adapter == null -> Text("ამ მოწყობილობას Bluetooth არ აქვს.", color = Mut)
                    !granted -> Text("აპლიკაციას სჭირდება Bluetooth-ის ნებართვა.", color = Mut)
                    !adapter.isEnabled -> Text("ჩართე Bluetooth და სცადე თავიდან.", color = Mut)
                    devices.isEmpty() -> Text(
                        "დაწყვილებული მოწყობილობა არ მოიძებნა. ტელეფონის Bluetooth-ის პარამეტრებში დააწყვილე სკანერი (სახელი ჩვეულებრივ OBDII-ა, PIN: 1234 ან 0000).",
                        color = Mut
                    )
                }
                devices.forEach { d ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(d) }.padding(vertical = 12.dp)) {
                        Text("🔌  " + (d.name ?: d.address), color = Tx, fontWeight = FontWeight.Medium)
                    }
                    HorizontalDivider(color = Line)
                }
                Row(Modifier.fillMaxWidth().clickable { onPick(null) }.padding(vertical = 12.dp)) {
                    Text("🧪  დემო რეჟიმი (სკანერის გარეშე)", color = Acc)
                }
            }
        }
    )
}

@Composable
fun DtcCard(d: Dtc, color: Color) {
    Box2(Modifier.padding(bottom = 10.dp)) {
        Text(d.code, color = color, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        Text(d.title, color = Tx, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp))
        if (d.hint.isNotEmpty()) Text(d.hint, color = Mut, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
fun ScanTab(vm: Vm) {
    var confirm by remember { mutableStateOf(false) }
    Button(
        onClick = { vm.scan() }, enabled = vm.connected && !vm.busy,
        modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(16.dp)
    ) { Text(if (vm.scanned) "თავიდან სკანირება" else "სკანირების დაწყება", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
    Spacer(Modifier.height(14.dp))

    if (!vm.scanned) {
        Text(
            if (vm.connected) "დააჭირე ღილაკს და აპლიკაცია წაიკითხავს მანქანის შეცდომის კოდებს."
            else "1. ჩასვი სკანერი მანქანის OBD2 ბუდეში\n2. ჩართე ანთება\n3. დააჭირე „დაკავშირება“-ს და აირჩიე სკანერი",
            color = Mut, lineHeight = 24.sp
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            vm.mil?.let {
                Text(
                    if (it) "⚠ Check Engine ნათურა ანთია" else "✓ Check Engine ნათურა არ ანთია",
                    color = if (it) Acc else Green, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            if (vm.codes.isEmpty() && vm.pending.isEmpty())
                Box2(border = Green) { Text("✓ შეცდომის კოდები არ მოიძებნა", color = Green, fontWeight = FontWeight.Bold, fontSize = 17.sp) }
            if (vm.codes.isNotEmpty())
                Text("აქტიური კოდები (${vm.codes.size})", color = Tx, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
        }
        items(vm.codes) { DtcCard(it, Red) }
        if (vm.pending.isNotEmpty()) {
            item {
                Text("მოლოდინში მყოფი კოდები (${vm.pending.size})", color = Tx, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                Text("ხარვეზი დაფიქსირდა, მაგრამ ჯერ არ დადასტურებულა", color = Mut, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
            items(vm.pending) { DtcCard(it, Acc) }
        }
        if (vm.codes.isNotEmpty() || vm.pending.isNotEmpty()) item {
            OutlinedButton(onClick = { confirm = true }, enabled = !vm.busy, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text("კოდების წაშლა (Check Engine-ის ჩაქრობა)", color = Red)
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("წავშალო კოდები?") },
        text = { Text("კოდების წაშლა ხარვეზს არ ასწორებს — თუ მიზეზი არ აღმოიფხვრა, ნათურა ისევ აინთება. წაშლისას ანთება ჩართული უნდა იყოს, ძრავა კი გამორთული.") },
        confirmButton = { TextButton(onClick = { confirm = false; vm.clearCodes() }) { Text("წაშლა", color = Red) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("გაუქმება") } }
    )
}

@Composable
fun LiveTab(vm: Vm, onAsk: (String) -> Unit) {
    LaunchedEffect(vm.connected) {
        while (isActive && vm.connected) { vm.pollLive(); delay(300) }
    }
    if (!vm.connected) { Text("ცოცხალი მონაცემების სანახავად დაუკავშირდი სკანერს.", color = Mut); return }
    val rows = PIDS.map { Triple(it.name, vm.live[it.name], it.unit) } + Triple(VOLT, vm.live[VOLT], "V")
    val shown = rows.filter { it.second != null }
    if (shown.isEmpty()) { Text("მონაცემები იტვირთება…", color = Mut); return }
    val alerts = Alerts.check(vm.live)
    LazyColumn(Modifier.fillMaxSize()) {
        if (alerts.isEmpty()) item {
            Text("✓ საშიში მაჩვენებლები არ ფიქსირდება", color = Green, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
        }
        items(alerts) { a ->
            val c = if (a.critical) Red else Acc
            Box2(Modifier.padding(bottom = 10.dp), border = c) {
                Text((if (a.critical) "⛔ " else "⚠ ") + a.title, color = c, fontWeight = FontWeight.Bold)
                Text(a.text, color = Tx, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                if (Ai.ENDPOINT.isNotEmpty()) TextButton(onClick = { onAsk("გაფრთხილება: ${a.title}. რას ნიშნავს და რა გავაკეთო?") }) {
                    Text("ჰკითხე AI მრჩეველს")
                }
            }
        }
        items(shown.chunked(2)) { pair ->
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { r ->
                    Box2(Modifier.weight(1f)) {
                        Text(r.first, color = Mut, fontSize = 13.sp)
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(r.second ?: "—", color = Acc, fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                            Text(" " + r.third, color = Mut, fontSize = 13.sp, modifier = Modifier.padding(bottom = 5.dp))
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun HistoryTab(vm: Vm) {
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy  HH:mm", Locale.US) }
    if (vm.history.isEmpty()) { Text("სკანირების ისტორია ცარიელია.", color = Mut); return }
    LazyColumn(Modifier.fillMaxSize()) {
        items(vm.history) { s ->
            Box2(Modifier.padding(bottom = 10.dp)) {
                Text(fmt.format(Date(s.time)), color = Mut, fontSize = 13.sp)
                if (s.codes.isEmpty()) Text("✓ კოდები არ მოიძებნა", color = Green, modifier = Modifier.padding(top = 4.dp))
                s.codes.forEach { c ->
                    Row(Modifier.padding(top = 6.dp)) {
                        Text(c, color = Acc, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.width(10.dp))
                        Text(DtcDb.lookup(c).title, color = Tx, fontSize = 14.sp)
                    }
                }
            }
        }
        item { TextButton(onClick = { vm.clearHistory() }, modifier = Modifier.fillMaxWidth()) { Text("ისტორიის გასუფთავება", color = Mut) } }
    }
}

@Composable
fun AiTab(vm: Vm) {
    var text by remember { mutableStateOf("") }
    val state = rememberLazyListState()
    LaunchedEffect(vm.chat.size, vm.aiBusy) {
        if (vm.chat.isNotEmpty()) state.animateScrollToItem(vm.chat.size - 1)
    }
    if (Ai.ENDPOINT.isEmpty()) {
        Text("AI მრჩეველი ჯერ არ არის მიერთებული სერვერთან.", color = Mut)
        return
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = state) {
            if (vm.chat.isEmpty()) item {
                Text(
                    "დამისვი კითხვა მანქანის ხარვეზზე. თუ სკანირება გაკეთებული გაქვს, ნაპოვნ კოდებს და მონაცემებს ვხედავ.",
                    color = Mut, lineHeight = 22.sp
                )
                if (vm.codes.isNotEmpty() || vm.pending.isNotEmpty())
                    OutlinedButton(
                        onClick = { vm.ask("ამიხსენი ნაპოვნი კოდები და მითხარი, რა შევამოწმო ჯერ.") },
                        modifier = Modifier.padding(top = 12.dp)
                    ) { Text("ამიხსენი ნაპოვნი კოდები") }
            }
            items(vm.chat) { msg ->
                val me = msg.first == "user"
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = if (me) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        color = if (me) Color(0xFF3A2A08) else CardC,
                        shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 300.dp)
                    ) { Text(msg.second, color = Tx, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.padding(12.dp)) }
                }
            }
            if (vm.aiBusy) item { Text("მრჩეველი ფიქრობს…", color = Mut, fontSize = 13.sp) }
        }
        vm.aiLeft?.let {
            Text("დღეს დარჩენილია $it კითხვა", color = Mut, fontSize = 12.sp, modifier = Modifier.padding(vertical = 4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = text, onValueChange = { if (it.length <= 500) text = it },
                modifier = Modifier.weight(1f), placeholder = { Text("კითხვა მანქანაზე…") },
                maxLines = 3, enabled = !vm.aiBusy
            )
            Spacer(Modifier.width(8.dp))
            Button(onClick = { vm.ask(text); text = "" }, enabled = !vm.aiBusy && text.isNotBlank()) { Text("➤") }
        }
    }
}
