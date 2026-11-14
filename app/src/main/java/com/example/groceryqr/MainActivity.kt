package com.example.groceryqr

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.*
import android.print.*
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.oned.Code128Writer
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.text.SimpleDateFormat
import java.util.*

// ---------------- models ----------------
data class Item(val code: String, val name: String, val size: String,
                val price: Double, val gst: Double, val image: String = "")
data class Line(val name: String, val size: String, val qty: Int, val price: Double, val gst: Double)
data class Invoice(val no: String, val date: String, val customer: String, val lines: List<Line>)
data class Biz(val name: String, val addr: String, val gstin: String, val phone: String,
               val footer: String, val prefix: String)

fun fmt(d: Double): String = String.format(Locale.US, "%.2f", d)
fun rs(d: Double) = "₹" + fmt(d)

fun totals(l: List<Line>): Triple<Double, Double, Double> {
    var t = 0.0; var b = 0.0
    l.forEach { val x = it.price * it.qty; t += x; b += x / (1 + it.gst / 100) }
    return Triple(b, t - b, t)
}

// ---------------- storage (all inside the app) ----------------
fun rd(ctx: Context, n: String): JSONArray =
    try { JSONArray(File(ctx.filesDir, n).readText()) } catch (e: Exception) { JSONArray() }
fun wr(ctx: Context, n: String, a: JSONArray) { File(ctx.filesDir, n).writeText(a.toString()) }

fun loadItems(ctx: Context): List<Item> = try {
    val a = rd(ctx, "barcode_items.json")
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        Item(o.getString("code"), o.getString("name"), o.getString("size"),
            o.getDouble("price"), o.getDouble("gst"), o.optString("image"))
    }
} catch (e: Exception) { emptyList() }

fun saveItems(ctx: Context, l: List<Item>) {
    val a = JSONArray()
    l.forEach {
        a.put(JSONObject().put("code", it.code).put("name", it.name).put("size", it.size)
            .put("price", it.price).put("gst", it.gst).put("image", it.image))
    }
    wr(ctx, "barcode_items.json", a)
}

fun loadInv(ctx: Context): List<Invoice> = try {
    val a = rd(ctx, "invoices.json")
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        val l = o.getJSONArray("lines")
        Invoice(o.getString("no"), o.getString("date"), o.getString("customer"),
            (0 until l.length()).map { j ->
                val x = l.getJSONObject(j)
                Line(x.getString("name"), x.getString("size"), x.getInt("qty"), x.getDouble("price"), x.getDouble("gst"))
            })
    }
} catch (e: Exception) { emptyList() }

fun saveInv(ctx: Context, l: List<Invoice>) {
    val a = JSONArray()
    l.forEach { inv ->
        val ls = JSONArray()
        inv.lines.forEach { ls.put(JSONObject().put("name", it.name).put("size", it.size).put("qty", it.qty).put("price", it.price).put("gst", it.gst)) }
        a.put(JSONObject().put("no", inv.no).put("date", inv.date).put("customer", inv.customer).put("lines", ls))
    }
    wr(ctx, "invoices.json", a)
}

fun loadBiz(ctx: Context): Biz {
    val p = ctx.getSharedPreferences("biz", 0)
    return Biz(p.getString("name", "") ?: "", p.getString("addr", "") ?: "", p.getString("gstin", "") ?: "",
        p.getString("phone", "") ?: "", p.getString("footer", "Thank you! Visit again.") ?: "",
        p.getString("prefix", "INV") ?: "INV")
}

fun saveBiz(ctx: Context, b: Biz) {
    ctx.getSharedPreferences("biz", 0).edit().putString("name", b.name).putString("addr", b.addr)
        .putString("gstin", b.gstin).putString("phone", b.phone).putString("footer", b.footer)
        .putString("prefix", b.prefix).apply()
}

// ---------------- barcode + labels ----------------
fun barcode(code: String): Bitmap {
    val m = Code128Writer().encode(code, BarcodeFormat.CODE_128, 600, 150)
    val b = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
    for (x in 0 until m.width) for (y in 0 until m.height) b.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
    return b
}

fun label(i: Item): Bitmap {
    val bc = barcode(i.code)
    val b = Bitmap.createBitmap(640, 330, Bitmap.Config.ARGB_8888)
    val c = Canvas(b); c.drawColor(Color.WHITE)
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = Color.BLACK; p.textAlign = Paint.Align.CENTER
    p.textSize = 34f; p.isFakeBoldText = true
    c.drawText("${i.name} ${i.size}".take(28), 320f, 42f, p)
    c.drawBitmap(bc, null, Rect(20, 60, 620, 230), null)
    p.isFakeBoldText = false; p.textSize = 28f
    c.drawText(i.code, 320f, 265f, p)
    p.isFakeBoldText = true; p.textSize = 34f
    c.drawText("Rs ${fmt(i.price)} (incl. GST)", 320f, 312f, p)
    return b
}

fun labelsPdf(ctx: Context, i: Item, copies: Int): File {
    val doc = PdfDocument(); val bmp = label(i)
    val perPage = 12; val pages = (copies + perPage - 1) / perPage
    for (pg in 0 until pages) {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, pg + 1).create())
        val n = minOf(perPage, copies - pg * perPage)
        for (k in 0 until n) {
            val x = 30 + (k % 2) * 270; val y = 30 + (k / 2) * 135
            page.canvas.drawBitmap(bmp, null, Rect(x, y, x + 255, y + 131), null)
        }
        doc.finishPage(page)
    }
    val f = File(File(ctx.filesDir, "labels").apply { mkdirs() }, "${i.code}.pdf")
    f.outputStream().use { doc.writeTo(it) }; doc.close()
    return f
}

// ---------------- invoice PDF ----------------
fun drawPage(c: Canvas, inv: Invoice, biz: Biz, chunk: List<Line>, startNo: Int, last: Boolean, pg: Int, pgs: Int) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.color = Color.BLACK; p.strokeWidth = 0.8f
    fun t(s: String, x: Float, y: Float, size: Float = 11f, bold: Boolean = false, right: Boolean = false) {
        p.textSize = size; p.isFakeBoldText = bold
        p.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
        c.drawText(s, x, y, p)
    }
    c.drawColor(Color.WHITE)
    t(biz.name.ifBlank { "Your Business Name" }, 30f, 45f, 20f, true)
    t(biz.addr, 30f, 62f)
    t("GSTIN: ${biz.gstin}   Ph: ${biz.phone}", 30f, 77f)
    t("TAX INVOICE", 565f, 45f, 16f, true, true)
    t("No: ${inv.no}", 565f, 62f, right = true)
    t("Date: ${inv.date}", 565f, 77f, right = true)
    t("Bill to: ${inv.customer.ifBlank { "Walk-in customer" }}", 30f, 105f, 12f, true)
    var y = 135f
    c.drawLine(30f, y - 14f, 565f, y - 14f, p)
    t("#", 30f, y, bold = true); t("Item", 50f, y, bold = true)
    t("Qty", 330f, y, bold = true, right = true); t("Rate", 390f, y, bold = true, right = true)
    t("GST%", 440f, y, bold = true, right = true); t("Amount", 565f, y, bold = true, right = true)
    y += 6f; c.drawLine(30f, y, 565f, y, p); y += 16f
    chunk.forEachIndexed { k, l ->
        t("${startNo + k + 1}", 30f, y); t("${l.name} ${l.size}".take(40), 50f, y)
        t("${l.qty}", 330f, y, right = true); t(fmt(l.price), 390f, y, right = true)
        t(fmt(l.gst), 440f, y, right = true); t(fmt(l.price * l.qty), 565f, y, right = true)
        y += 18f
    }
    c.drawLine(30f, y - 8f, 565f, y - 8f, p)
    if (last) {
        val (b, tx, tot) = totals(inv.lines)
        y += 10f
        t("(Rates include GST)", 30f, y, 10f)
        t("Taxable value: Rs ${fmt(b)}", 565f, y, right = true); y += 16f
        t("CGST: Rs ${fmt(tx / 2)}", 565f, y, right = true); y += 16f
        t("SGST: Rs ${fmt(tx / 2)}", 565f, y, right = true); y += 22f
        t("TOTAL: Rs ${fmt(tot)}", 565f, y, 14f, true, true)
    }
    t(biz.footer, 30f, 810f, 10f)
    t("Page $pg/$pgs", 565f, 810f, 10f, right = true)
}

fun makePdf(ctx: Context, inv: Invoice, biz: Biz): File {
    val doc = PdfDocument()
    val ch = if (inv.lines.isEmpty()) listOf(emptyList<Line>()) else inv.lines.chunked(28)
    ch.forEachIndexed { i, part ->
        val pg = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, i + 1).create())
        drawPage(pg.canvas, inv, biz, part, i * 28, i == ch.size - 1, i + 1, ch.size)
        doc.finishPage(pg)
    }
    val f = File(File(ctx.filesDir, "invoices").apply { mkdirs() }, "${inv.no}.pdf")
    f.outputStream().use { doc.writeTo(it) }; doc.close()
    return f
}

// opens Android print dialog: choose a printer, or "Save as PDF"
fun printPdf(ctx: Context, f: File) {
    val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
    pm.print(f.name, object : PrintDocumentAdapter() {
        override fun onLayout(o: PrintAttributes?, n: PrintAttributes?, c: CancellationSignal?,
                              cb: LayoutResultCallback?, e: Bundle?) {
            cb?.onLayoutFinished(PrintDocumentInfo.Builder(f.name)
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build(), true)
        }
        override fun onWrite(pages: Array<out PageRange>?, d: ParcelFileDescriptor?, c: CancellationSignal?,
                             cb: WriteResultCallback?) {
            try {
                FileInputStream(f).use { i -> FileOutputStream(d!!.fileDescriptor).use { o -> i.copyTo(o) } }
                cb?.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) { cb?.onWriteFailed(e.message) }
        }
    }, null)
}

// ---------------- UI ----------------
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } })
        },
        content = content)
}

@Composable
fun F(label: String, v: String, set: (String) -> Unit, enabled: Boolean = true) {
    OutlinedTextField(v, set, label = { Text(label) }, singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth())
}

@Composable
fun App() {
    val ctx = LocalContext.current
    var screen by remember { mutableStateOf("home") }
    var editNo by remember { mutableStateOf("") }
    val catalog = remember { mutableStateListOf<Item>().apply { addAll(loadItems(ctx)) } }
    val invs = remember { mutableStateListOf<Invoice>().apply { addAll(loadInv(ctx)) } }
    val bill = remember { mutableStateMapOf<String, Pair<Item, Int>>() }
    when (screen) {
        "barcodes" -> BarcodeScreen(catalog) { screen = "home" }
        "bill" -> BillScreen(catalog, bill, invs, { screen = "home" }) { no -> editNo = no; screen = "edit" }
        "invoices" -> InvoiceList(invs, { screen = "home" }) { no -> editNo = no; screen = "edit" }
        "edit" -> InvoiceEdit(editNo, invs) { screen = "invoices" }
        "settings" -> SettingsScreen { screen = "home" }
        else -> Home { screen = it }
    }
}

@Composable
fun Home(go: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
        Text("Grocery Billing", style = MaterialTheme.typography.headlineMedium)
        listOf("Barcodes" to "barcodes", "New bill (scan)" to "bill", "Invoices" to "invoices",
            "Invoice template / settings" to "settings").forEach { (t, k) ->
            Button({ go(k) }, Modifier.fillMaxWidth().height(56.dp)) { Text(t) }
        }
    }
}

@Composable
fun BarcodeScreen(catalog: MutableList<Item>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<Item?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<Item?>(null) }
    var del by remember { mutableStateOf<Item?>(null) }
    Page("Barcodes", onBack) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
                items(catalog.toList(), key = { it.code }) { it ->
                    Card(Modifier.fillMaxWidth().padding(4.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(it.name, style = MaterialTheme.typography.titleMedium)
                                Text("${it.size} • ${rs(it.price)} • GST ${it.gst}%")
                                Text(it.code, style = MaterialTheme.typography.bodySmall)
                            }
                            IconButton(onClick = { show = it }) { Icon(Icons.Default.QrCode, "Barcode") }
                            IconButton(onClick = { editing = it; isNew = false }) { Icon(Icons.Default.Edit, "Edit") }
                            IconButton(onClick = { del = it }) { Icon(Icons.Default.Delete, "Delete") }
                        }
                    }
                }
            }
            FloatingActionButton(onClick = {
                var c: String
                do { c = "G" + (100000..999999).random() } while (catalog.any { it.code == c })
                editing = Item(c, "", "", 0.0, 5.0); isNew = true
            }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Icon(Icons.Default.Add, "Add") }
        }
    }
    editing?.let { cur ->
        ItemDialog(cur, isNew, onDismiss = { editing = null }) { saved ->
            val idx = catalog.indexOfFirst { it.code == saved.code }
            if (idx >= 0 && isNew) {
                Toast.makeText(ctx, "This code already exists", Toast.LENGTH_SHORT).show()
            } else {
                if (idx >= 0) catalog[idx] = saved else catalog.add(saved)
                saveItems(ctx, catalog); editing = null
                if (isNew) show = saved
            }
        }
    }
    del?.let { d ->
        AlertDialog(onDismissRequest = { del = null },
            title = { Text("Delete ${d.name}?") },
            text = { Text("Its barcode will stop working in the app.") },
            confirmButton = { TextButton({ catalog.remove(d); saveItems(ctx, catalog); del = null }) { Text("Delete") } },
            dismissButton = { TextButton({ del = null }) { Text("Cancel") } })
    }
    show?.let { i ->
        var copies by remember(i.code) { mutableStateOf("12") }
        val bmp = remember(i) { label(i) }
        AlertDialog(onDismissRequest = { show = null },
            title = { Text("Barcode") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(bmp.asImageBitmap(), "Barcode", Modifier.fillMaxWidth())
                    F("Number of labels", copies, { copies = it.filter { c -> c.isDigit() } })
                }
            },
            confirmButton = {
                TextButton({
                    val n = (copies.toIntOrNull() ?: 1).coerceIn(1, 500)
                    printPdf(ctx, labelsPdf(ctx, i, n))
                }) { Text("Print / Save PDF") }
            },
            dismissButton = { TextButton({ show = null }) { Text("Close") } })
    }
}

@Composable
fun ItemDialog(cur: Item, isNew: Boolean, onDismiss: () -> Unit, onSave: (Item) -> Unit) {
    val ctx = LocalContext.current
    var code by remember { mutableStateOf(cur.code) }
    var name by remember { mutableStateOf(cur.name) }
    var size by remember { mutableStateOf(cur.size) }
    var price by remember { mutableStateOf(if (cur.price == 0.0) "" else cur.price.toString()) }
    var gst by remember { mutableStateOf(cur.gst.toString()) }
    var image by remember { mutableStateOf(cur.image) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try {
            val f = File(ctx.filesDir, "img_" + cur.code + ".jpg")
            ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            image = f.absolutePath
        } catch (e: Exception) { }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Item details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                F("Barcode number (letters/digits)", code, { code = it.filter { c -> c.isLetterOrDigit() }.uppercase() }, isNew)
                F("Name", name, { name = it })
                F("Size / weight (e.g. 1 kg)", size, { size = it })
                F("Price (incl. GST)", price, { price = it })
                F("GST %", gst, { gst = it })
                Button({ picker.launch("image/*") }) { Text(if (image.isEmpty()) "Add photo" else "Change photo") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val p = price.toDoubleOrNull()
                if (name.isNotBlank() && p != null && code.isNotBlank())
                    onSave(Item(code, name.trim(), size.trim(), p, gst.toDoubleOrNull() ?: 0.0, image))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun BillScreen(catalog: List<Item>, bill: MutableMap<String, Pair<Item, Int>>, invs: MutableList<Invoice>,
               onBack: () -> Unit, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    var pending by remember { mutableStateOf<Item?>(null) }
    var msg by remember { mutableStateOf("") }
    var customer by remember { mutableStateOf("") }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents?.trim() ?: return@rememberLauncherForActivityResult
        val f = catalog.firstOrNull { it.code == text }
        if (f == null) msg = "Barcode $text is not in your items" else { pending = f; msg = "" }
    }
    val lines = bill.values.map { (i, q) -> Line(i.name, i.size, q, i.price, i.gst) }
    val (base, tax, total) = totals(lines)
    Page("New bill", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp)) {
            Button({ scanner.launch(ScanOptions().setPrompt("Scan item barcode").setBeepEnabled(true).setOrientationLocked(false)) },
                Modifier.fillMaxWidth()) { Text("Scan item") }
            if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
            LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp)) {
                items(bill.values.toList(), key = { it.first.code }) { (i, q) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${i.name} ${i.size}")
                            Text("$q × ${rs(i.price)} (GST ${i.gst}%)", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(rs(i.price * q))
                        IconButton({ if (q > 1) bill[i.code] = i to q - 1 else bill.remove(i.code) }) { Icon(Icons.Default.Remove, "less") }
                        IconButton({ bill[i.code] = i to q + 1 }) { Icon(Icons.Default.Add, "more") }
                    }
                    HorizontalDivider()
                }
            }
            Text("Taxable value: ${rs(base)}")
            Text("CGST: ${rs(tax / 2)}")
            Text("SGST: ${rs(tax / 2)}")
            Text("Total: ${rs(total)}", style = MaterialTheme.typography.headlineSmall)
            F("Customer name (optional)", customer, { customer = it })
            Button({
                if (lines.isNotEmpty()) {
                    val p = ctx.getSharedPreferences("biz", 0)
                    val n = p.getInt("counter", 0) + 1
                    p.edit().putInt("counter", n).apply()
                    val biz = loadBiz(ctx)
                    val inv = Invoice("${biz.prefix}-${n.toString().padStart(4, '0')}",
                        SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.getDefault()).format(Date()),
                        customer.trim(), lines)
                    invs.add(0, inv); saveInv(ctx, invs); makePdf(ctx, inv, biz)
                    bill.clear(); customer = ""; onDone(inv.no)
                }
            }, Modifier.fillMaxWidth()) { Text("Generate invoice PDF") }
        }
    }
    pending?.let { i ->
        val bmp = remember(i.code) { if (i.image.isNotEmpty()) BitmapFactory.decodeFile(i.image) else null }
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Confirm item") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(220.dp)) else Text("(no photo saved)")
                    Text("${i.name} ${i.size}", style = MaterialTheme.typography.titleMedium)
                    Text("${rs(i.price)} • GST ${i.gst}%")
                }
            },
            confirmButton = {
                TextButton({ bill[i.code] = i to ((bill[i.code]?.second ?: 0) + 1); pending = null }) { Text("Add to bill") }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } })
    }
}

@Composable
fun InvoiceList(invs: MutableList<Invoice>, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    Page("Invoices", onBack) { pad ->
        if (invs.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { Text("No invoices yet") }
        } else {
            LazyColumn(Modifier.padding(pad).padding(8.dp)) {
                items(invs.toList(), key = { it.no }) { inv ->
                    Card(Modifier.fillMaxWidth().padding(4.dp).clickable { onOpen(inv.no) }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${inv.no} • ${inv.customer.ifBlank { "Walk-in" }}", style = MaterialTheme.typography.titleMedium)
                                Text("${inv.date} • ${rs(totals(inv.lines).third)}")
                            }
                            IconButton({
                                invs.remove(inv); saveInv(ctx, invs)
                                File(File(ctx.filesDir, "invoices"), inv.no + ".pdf").delete()
                            }) { Icon(Icons.Default.Delete, "Delete") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InvoiceEdit(no: String, invs: MutableList<Invoice>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val start = invs.firstOrNull { it.no == no }
    if (start == null) {
        Page("Invoice", onBack) { pad -> Text("Invoice not found", Modifier.padding(pad).padding(16.dp)) }
        return
    }
    var customer by remember(no) { mutableStateOf(start.customer) }
    val lines = remember(no) { mutableStateListOf<Line>().apply { addAll(start.lines) } }
    var editIdx by remember { mutableStateOf(-1) }
    fun persist(): File {
        val inv = Invoice(no, start.date, customer.trim(), lines.toList())
        val i = invs.indexOfFirst { it.no == no }
        if (i >= 0) invs[i] = inv
        saveInv(ctx, invs)
        return makePdf(ctx, inv, loadBiz(ctx))
    }
    val (b, tx, tot) = totals(lines.toList())
    Page("Invoice $no", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(12.dp)) {
            F("Customer name", customer, { customer = it })
            LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp)) {
                items(lines.indices.toList()) { idx ->
                    val l = lines[idx]
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${l.name} ${l.size}")
                            Text("${l.qty} × ${rs(l.price)} (GST ${l.gst}%)", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(rs(l.price * l.qty))
                        IconButton({ editIdx = idx }) { Icon(Icons.Default.Edit, "Edit") }
                        IconButton({ lines.removeAt(idx) }) { Icon(Icons.Default.Delete, "Delete") }
                    }
                    HorizontalDivider()
                }
            }
            Text("Taxable value: ${rs(b)}")
            Text("CGST: ${rs(tx / 2)}   SGST: ${rs(tx / 2)}")
            Text("Total: ${rs(tot)}", style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ persist(); Toast.makeText(ctx, "Saved. PDF updated.", Toast.LENGTH_SHORT).show() },
                    Modifier.weight(1f)) { Text("Save") }
                Button({ printPdf(ctx, persist()) }, Modifier.weight(1f)) { Text("Print / PDF") }
            }
        }
    }
    if (editIdx >= 0 && editIdx < lines.size) {
        LineDialog(lines[editIdx], { editIdx = -1 }) { lines[editIdx] = it; editIdx = -1 }
    }
}

@Composable
fun LineDialog(l: Line, onDismiss: () -> Unit, onSave: (Line) -> Unit) {
    var name by remember { mutableStateOf(l.name) }
    var qty by remember { mutableStateOf(l.qty.toString()) }
    var price by remember { mutableStateOf(l.price.toString()) }
    var gst by remember { mutableStateOf(l.gst.toString()) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Edit line") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                F("Item", name, { name = it })
                F("Quantity", qty, { qty = it })
                F("Price (incl. GST)", price, { price = it })
                F("GST %", gst, { gst = it })
            }
        },
        confirmButton = {
            TextButton({
                val q = qty.toIntOrNull(); val p = price.toDoubleOrNull()
                if (q != null && q > 0 && p != null) onSave(Line(name.trim(), l.size, q, p, gst.toDoubleOrNull() ?: 0.0))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val b0 = remember { loadBiz(ctx) }
    var name by remember { mutableStateOf(b0.name) }
    var addr by remember { mutableStateOf(b0.addr) }
    var gstin by remember { mutableStateOf(b0.gstin) }
    var phone by remember { mutableStateOf(b0.phone) }
    var footer by remember { mutableStateOf(b0.footer) }
    var prefix by remember { mutableStateOf(b0.prefix) }
    Page("Invoice template", onBack) { pad ->
        Column(Modifier.padding(pad).padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            F("Business name", name, { name = it })
            F("Address", addr, { addr = it })
            F("GSTIN", gstin, { gstin = it })
            F("Phone", phone, { phone = it })
            F("Invoice number prefix", prefix, { prefix = it.filter { c -> c.isLetterOrDigit() } })
            F("Footer / terms", footer, { footer = it })
            Button({
                saveBiz(ctx, Biz(name.trim(), addr.trim(), gstin.trim(), phone.trim(), footer.trim(), prefix.ifBlank { "INV" }))
                Toast.makeText(ctx, "Template saved", Toast.LENGTH_SHORT).show()
            }, Modifier.fillMaxWidth()) { Text("Save template") }
        }
    }
}
