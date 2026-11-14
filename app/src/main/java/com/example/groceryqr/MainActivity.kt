package com.example.groceryqr

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.Color as UiColor
import java.io.*
import java.text.SimpleDateFormat
import java.util.*

// ---------------- models ----------------
data class Item(val code: String, val name: String, val size: String,
                val price: Double, val gst: Double, val image: String = "",
                val stock: Int = 0, val minStock: Int = 0)
data class Line(val name: String, val size: String, val qty: Int, val price: Double, val gst: Double)
data class Invoice(val no: String, val date: String, val customer: String, val lines: List<Line>,
                   val discount: Double = 0.0, val payMode: String = "Cash", val paid: Boolean = true, val phone: String = "")
data class Biz(val name: String, val addr: String, val gstin: String, val phone: String,
               val footer: String, val prefix: String, val upi: String = "")

fun fmt(d: Double): String = String.format(Locale.US, "%.2f", d)
fun rs(d: Double) = "₹" + fmt(d)

fun totals(l: List<Line>, disc: Double = 0.0): Triple<Double, Double, Double> {
    var t = 0.0; var b = 0.0
    l.forEach { val x = it.price * it.qty; t += x; b += x / (1 + it.gst / 100) }
    val d = disc.coerceIn(0.0, t); val f = if (t > 0) (t - d) / t else 1.0
    return Triple(b * f, (t - b) * f, t - d)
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
            o.getDouble("price"), o.getDouble("gst"), o.optString("image"),
            o.optInt("stock", 0), o.optInt("minStock", 0))
    }
} catch (e: Exception) { emptyList() }

fun saveItems(ctx: Context, l: List<Item>) {
    val a = JSONArray()
    l.forEach {
        a.put(JSONObject().put("code", it.code).put("name", it.name).put("size", it.size)
            .put("price", it.price).put("gst", it.gst).put("image", it.image).put("stock", it.stock).put("minStock", it.minStock))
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
            },
            o.optDouble("discount", 0.0), o.optString("payMode", "Cash"), o.optBoolean("paid", true), o.optString("phone", ""))
    }
} catch (e: Exception) { emptyList() }

fun saveInv(ctx: Context, l: List<Invoice>) {
    val a = JSONArray()
    l.forEach { inv ->
        val ls = JSONArray()
        inv.lines.forEach { ls.put(JSONObject().put("name", it.name).put("size", it.size).put("qty", it.qty).put("price", it.price).put("gst", it.gst)) }
        a.put(JSONObject().put("no", inv.no).put("date", inv.date).put("customer", inv.customer).put("lines", ls)
            .put("discount", inv.discount).put("payMode", inv.payMode).put("paid", inv.paid).put("phone", inv.phone))
    }
    wr(ctx, "invoices.json", a)
}

fun loadBiz(ctx: Context): Biz {
    val p = ctx.getSharedPreferences("biz", 0)
    return Biz(p.getString("name", "") ?: "", p.getString("addr", "") ?: "", p.getString("gstin", "") ?: "",
        p.getString("phone", "") ?: "", p.getString("footer", "Thank you! Visit again.") ?: "",
        p.getString("prefix", "INV") ?: "INV", p.getString("upi", "") ?: "")
}

fun saveBiz(ctx: Context, b: Biz) {
    ctx.getSharedPreferences("biz", 0).edit().putString("name", b.name).putString("addr", b.addr)
        .putString("gstin", b.gstin).putString("phone", b.phone).putString("footer", b.footer)
        .putString("prefix", b.prefix).putString("upi", b.upi).apply()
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

fun qrBitmap(text: String): Bitmap {
    val n = 300
    val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, n, n)
    val b = Bitmap.createBitmap(n, n, Bitmap.Config.RGB_565)
    for (x in 0 until n) for (y in 0 until n) b.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
    return b
}

// sends the bill as text: straight to the customer's WhatsApp if a phone is saved, else the share sheet
fun shareInvoice(ctx: Context, inv: Invoice, biz: Biz) {
    val tot = totals(inv.lines, inv.discount).third
    val sb = StringBuilder()
    sb.append("*${biz.name.ifBlank { "Invoice" }}*\n${inv.no} | ${inv.date}\n")
    if (inv.customer.isNotBlank()) sb.append("Customer: ${inv.customer}\n")
    sb.append("\n")
    inv.lines.forEach { sb.append("${it.name} ${it.size} x${it.qty} = Rs ${fmt(it.price * it.qty)}\n") }
    if (inv.discount > 0) sb.append("Discount: -Rs ${fmt(inv.discount)}\n")
    sb.append("\n*Total: Rs ${fmt(tot)}* (incl. GST)\nPayment: ${inv.payMode} - ${if (inv.paid) "PAID" else "UNPAID"}\n")
    if (!inv.paid && biz.upi.isNotBlank()) sb.append("Pay via UPI: ${biz.upi}\n")
    sb.append(biz.footer)
    val text = sb.toString()
    val digits = inv.phone.filter { it.isDigit() }
    try {
        if (digits.length >= 10) {
            val num = if (digits.length == 10) "91$digits" else digits
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$num?text=" + Uri.encode(text))))
        } else {
            val i = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text) }
            ctx.startActivity(Intent.createChooser(i, "Share invoice"))
        }
    } catch (e: Exception) { Toast.makeText(ctx, "Could not open sharing", Toast.LENGTH_SHORT).show() }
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
        val (b, tx, tot) = totals(inv.lines, inv.discount)
        y += 10f
        val top = y
        t("(Rates include GST)", 30f, y, 10f)
        if (inv.discount > 0) { t("Discount: -Rs ${fmt(inv.discount)}", 565f, y, right = true); y += 16f }
        t("Taxable value: Rs ${fmt(b)}", 565f, y, right = true); y += 16f
        t("CGST: Rs ${fmt(tx / 2)}", 565f, y, right = true); y += 16f
        t("SGST: Rs ${fmt(tx / 2)}", 565f, y, right = true); y += 22f
        t("TOTAL: Rs ${fmt(tot)}", 565f, y, 14f, true, true)
        y += 18f
        t("Payment: ${inv.payMode} - ${if (inv.paid) "PAID" else "UNPAID"}", 565f, y, 11f, true, true)
        if (!inv.paid && biz.upi.isNotBlank()) {
            val q = qrBitmap("upi://pay?pa=${biz.upi}&pn=${Uri.encode(biz.name)}&am=${fmt(tot)}&cu=INR&tn=${inv.no}")
            c.drawBitmap(q, null, Rect(30, (top + 8f).toInt(), 120, (top + 98f).toInt()), null)
            t("Scan to pay (UPI)", 30f, top + 112f, 9f)
        }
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
        setContent { AppTheme { App() } }
    }
}

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) darkColorScheme(
        primary = UiColor(0xFF6FD3A0), onPrimary = UiColor(0xFF00391F),
        primaryContainer = UiColor(0xFF0E4B33), onPrimaryContainer = UiColor(0xFFC8F5DD),
        secondary = UiColor(0xFFFFB454), background = UiColor(0xFF0F1512), onBackground = UiColor(0xFFE1E8E3),
        surface = UiColor(0xFF18211C), onSurface = UiColor(0xFFE1E8E3),
        surfaceVariant = UiColor(0xFF22302A), onSurfaceVariant = UiColor(0xFFB6C4BB),
        outline = UiColor(0xFF5A6B61), error = UiColor(0xFFFFB4AB))
    else lightColorScheme(
        primary = UiColor(0xFF0F6B4A), onPrimary = UiColor.White,
        primaryContainer = UiColor(0xFFD3F2E1), onPrimaryContainer = UiColor(0xFF06382A),
        secondary = UiColor(0xFFE08A00), background = UiColor(0xFFF3F6F4), onBackground = UiColor(0xFF161C19),
        surface = UiColor.White, onSurface = UiColor(0xFF161C19),
        surfaceVariant = UiColor(0xFFE6EEE9), onSurfaceVariant = UiColor(0xFF48554E),
        outline = UiColor(0xFFA9B7AF), error = UiColor(0xFFB3261E))
    MaterialTheme(colorScheme = scheme,
        shapes = Shapes(small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp),
            large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp)),
        content = content)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    BackHandler(onBack = onBack)
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.background,
        topBar = {
            TopAppBar(title = { Text(title, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = cs.primary, titleContentColor = cs.onPrimary,
                    navigationIconContentColor = cs.onPrimary, actionIconContentColor = cs.onPrimary),
                modifier = Modifier.shadow(4.dp))
        },
        content = content)
}

@Composable
fun F(label: String, v: String, set: (String) -> Unit, enabled: Boolean = true, num: Boolean = false) {
    OutlinedTextField(v, set, label = { Text(label) }, singleLine = true, enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = if (num) KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
        modifier = Modifier.fillMaxWidth())
}

@Composable
fun PillChip(text: String, warn: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(50), color = if (warn) cs.error.copy(alpha = 0.15f) else cs.primaryContainer) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = if (warn) cs.error else cs.onPrimaryContainer, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun SelChip(text: String, sel: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(50), color = if (sel) cs.primary else cs.surfaceVariant,
        modifier = Modifier.clickable(onClick = onClick)) {
        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            color = if (sel) cs.onPrimary else cs.onSurfaceVariant, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun DetailsDialog(customer: String, onCustomer: (String) -> Unit, phone: String, onPhone: (String) -> Unit,
                  discount: String, onDiscount: (String) -> Unit, payMode: String, onPay: (String) -> Unit,
                  onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Bill details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                F("Customer name", customer, onCustomer)
                F("Customer phone (for WhatsApp)", phone, { onPhone(it.filter { c -> c.isDigit() }) }, num = true)
                F("Discount (Rs)", discount, onDiscount, num = true)
                Text("Payment", fontWeight = FontWeight.SemiBold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Cash", "UPI", "Card", "Credit").forEach { m -> SelChip(m, payMode == m) { onPay(m) } }
                }
                if (payMode == "Credit") Text("Credit bills stay UNPAID until you change the payment mode.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { Button(onClose) { Text("Done") } })
}

@Composable
fun Avatar(text: String, size: Int = 44) {
    Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center) {
        Text(text.take(1).uppercase(), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
}

@Composable
fun Thumb(i: Item) {
    val bmp = remember(i.image) {
        if (i.image.isNotEmpty()) BitmapFactory.decodeFile(i.image, BitmapFactory.Options().apply { inSampleSize = 4 }) else null
    }
    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),
        contentScale = ContentScale.Crop)
    else Avatar(i.name, 48)
}

@Composable
fun EmptyState(icon: ImageVector, text: String) {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.outline)
        Spacer(Modifier.height(12.dp))
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SumRow(label: String, value: String, big: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
            fontWeight = if (big) FontWeight.Bold else null)
        Text(value, style = if (big) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyMedium,
            fontWeight = if (big) FontWeight.Bold else FontWeight.Medium,
            color = if (big) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun SoftCard(mod: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(mod, shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(1.dp), content = content)
}

@Composable
fun Stepper(q: Int, onMinus: () -> Unit, onPlus: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onMinus) { Icon(Icons.Default.Remove, "less") }
        Text("$q", fontWeight = FontWeight.Bold)
        IconButton(onPlus) { Icon(Icons.Default.Add, "more") }
    }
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
        else -> Home(catalog, invs) { screen = it }
    }
}

@Composable
fun Tile(title: String, sub: String, icon: ImageVector, mod: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(mod.height(140.dp).clickable(onClick = onClick), shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        elevation = CardDefaults.cardElevation(2.dp)) {
        Column(Modifier.padding(16.dp).fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(cs.primaryContainer),
                contentAlignment = Alignment.Center) { Icon(icon, null, tint = cs.onPrimaryContainer) }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun Stat(label: String, value: String, mod: Modifier) {
    val cs = MaterialTheme.colorScheme
    Card(mod, shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = cs.surfaceVariant)) {
        Column(Modifier.padding(16.dp)) {
            Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = cs.primary)
            Text(label, color = cs.onSurfaceVariant)
        }
    }
}

@Composable
fun Home(catalog: List<Item>, invs: List<Invoice>, go: (String) -> Unit) {
    val today = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault()).format(Date())
    val todaySales = invs.filter { it.date.startsWith(today) }.sumOf { totals(it.lines, it.discount).third }
    val monthSales = invs.filter { it.date.length >= 10 && it.date.substring(3, 10) == today.substring(3) }
        .sumOf { totals(it.lines, it.discount).third }
    val pending = invs.filter { !it.paid }.sumOf { totals(it.lines, it.discount).third }
    val low = catalog.count { it.minStock > 0 && it.stock <= it.minStock }
    val ctx = LocalContext.current
    val biz = remember { loadBiz(ctx) }
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(cs.background).verticalScroll(rememberScrollState())) {
        Column(Modifier.fillMaxWidth()
            .background(cs.primary, RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
            .padding(24.dp, 32.dp, 24.dp, 28.dp)) {
            Text(biz.name.ifBlank { "Grocery Billing" }, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, color = cs.onPrimary)
            Text("Barcode billing and GST invoices", color = cs.onPrimary.copy(alpha = 0.8f))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Today's sales", rs(todaySales), Modifier.weight(1f))
                Stat("This month", rs(monthSales), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Pending dues", rs(pending), Modifier.weight(1f))
                Stat("Low stock items", low.toString(), Modifier.weight(1f))
            }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("Barcodes", "${catalog.size} items, labels", Icons.Default.QrCode, Modifier.weight(1f)) { go("barcodes") }
                Tile("New bill", "Scan and invoice", Icons.Default.QrCodeScanner, Modifier.weight(1f)) { go("bill") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("Invoices", "View, edit, print", Icons.Default.Description, Modifier.weight(1f)) { go("invoices") }
                Tile("Settings", "Invoice template", Icons.Default.Settings, Modifier.weight(1f)) { go("settings") }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun BarcodeScreen(catalog: MutableList<Item>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var editing by remember { mutableStateOf<Item?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf<Item?>(null) }
    var del by remember { mutableStateOf<Item?>(null) }
    var q by remember { mutableStateOf("") }
    Page("Barcodes", onBack) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (catalog.isEmpty()) EmptyState(Icons.Default.QrCode, "No items yet.\nTap Add item to create your first barcode.")
            else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 96.dp)) {
                item { F("Search items", q, { q = it }) }
                items(catalog.filter { q.isBlank() || it.name.contains(q, true) || it.code.contains(q, true) }, key = { it.code }) { itm ->
                    SoftCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Thumb(itm)
                            Column(Modifier.weight(1f)) {
                                Text("${itm.name} ${itm.size}", style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(rs(itm.price), fontWeight = FontWeight.Bold, color = cs.primary)
                                    PillChip("GST ${itm.gst}%")
                                    if (itm.minStock > 0 || itm.stock > 0) PillChip("Stock ${itm.stock}", itm.minStock > 0 && itm.stock <= itm.minStock)
                                }
                                Text(itm.code, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            IconButton(onClick = { show = itm }) { Icon(Icons.Default.QrCode, "Barcode", tint = cs.primary) }
                            IconButton(onClick = { editing = itm; isNew = false }) { Icon(Icons.Default.Edit, "Edit") }
                            IconButton(onClick = { del = itm }) { Icon(Icons.Default.Delete, "Delete", tint = cs.error) }
                        }
                    }
                }
            }
            ExtendedFloatingActionButton(onClick = {
                var c: String
                do { c = "G" + (100000..999999).random() } while (catalog.any { it.code == c })
                editing = Item(c, "", "", 0.0, 5.0); isNew = true
            }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
                icon = { Icon(Icons.Default.Add, null) }, text = { Text("Add item") })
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
            confirmButton = { TextButton({ catalog.remove(d); saveItems(ctx, catalog); del = null }) { Text("Delete", color = cs.error) } },
            dismissButton = { TextButton({ del = null }) { Text("Cancel") } })
    }
    show?.let { i ->
        var copies by remember(i.code) { mutableStateOf("12") }
        val bmp = remember(i) { label(i) }
        AlertDialog(onDismissRequest = { show = null },
            title = { Text("Barcode") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Card(shape = MaterialTheme.shapes.medium, colors = CardDefaults.cardColors(containerColor = UiColor.White)) {
                        Image(bmp.asImageBitmap(), "Barcode", Modifier.fillMaxWidth().padding(8.dp))
                    }
                    F("Number of labels", copies, { copies = it.filter { c -> c.isDigit() } }, num = true)
                }
            },
            confirmButton = {
                Button({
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
    var stock by remember { mutableStateOf(if (cur.stock == 0) "" else cur.stock.toString()) }
    var minStock by remember { mutableStateOf(if (cur.minStock == 0) "" else cur.minStock.toString()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try {
            val f = File(ctx.filesDir, "img_" + cur.code + ".jpg")
            ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            image = f.absolutePath
        } catch (e: Exception) { }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(if (isNew) "New item" else "Edit item") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                F("Barcode number (letters/digits)", code, { code = it.filter { c -> c.isLetterOrDigit() }.uppercase() }, isNew)
                F("Name", name, { name = it })
                F("Size / weight (e.g. 1 kg)", size, { size = it })
                F("Price (incl. GST)", price, { price = it }, num = true)
                F("GST %", gst, { gst = it }, num = true)
                F("Stock quantity (optional)", stock, { stock = it.filter { c -> c.isDigit() } })
                F("Low-stock alert at (optional)", minStock, { minStock = it.filter { c -> c.isDigit() } })
                OutlinedButton({ picker.launch("image/*") }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp))
                    Text(if (image.isEmpty()) "Add photo" else "Change photo")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = price.toDoubleOrNull()
                if (name.isNotBlank() && p != null && code.isNotBlank())
                    onSave(Item(code, name.trim(), size.trim(), p, gst.toDoubleOrNull() ?: 0.0, image,
                        stock.toIntOrNull() ?: 0, minStock.toIntOrNull() ?: 0))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun BillScreen(catalog: MutableList<Item>, bill: MutableMap<String, Pair<Item, Int>>, invs: MutableList<Invoice>,
               onBack: () -> Unit, onDone: (String) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    var pending by remember { mutableStateOf<Item?>(null) }
    var msg by remember { mutableStateOf("") }
    var customer by remember { mutableStateOf("") }
    var phone by remember { mutableStateOf("") }
    var discount by remember { mutableStateOf("") }
    var payMode by remember { mutableStateOf("Cash") }
    var showDetails by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents?.trim() ?: return@rememberLauncherForActivityResult
        val f = catalog.firstOrNull { it.code == text }
        if (f == null) msg = "Barcode $text is not in your items" else { pending = f; msg = "" }
    }
    val lines = bill.values.map { (i, q) -> Line(i.name, i.size, q, i.price, i.gst) }
    val gross = lines.sumOf { it.price * it.qty }
    val disc = (discount.toDoubleOrNull() ?: 0.0).coerceIn(0.0, gross)
    val (base, tax, total) = totals(lines, disc)
    Page("New bill", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Column(Modifier.padding(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ scanner.launch(ScanOptions().setPrompt("Scan item barcode").setBeepEnabled(true).setOrientationLocked(false)) },
                        Modifier.weight(1f).height(56.dp), shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(8.dp))
                        Text("Scan item", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton({ showSearch = true }, Modifier.height(56.dp), shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Default.Search, null); Spacer(Modifier.width(6.dp)); Text("Find")
                    }
                }
                if (msg.isNotEmpty()) Text(msg, color = cs.error, modifier = Modifier.padding(top = 6.dp))
            }
            Box(Modifier.weight(1f)) {
                if (bill.isEmpty()) EmptyState(Icons.Default.QrCodeScanner, "Scan an item barcode, or tap Find, to start the bill")
                else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 12.dp)) {
                    items(bill.values.toList(), key = { it.first.code }) { (i, q) ->
                        SoftCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Thumb(i)
                                Column(Modifier.weight(1f)) {
                                    Text("${i.name} ${i.size}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${rs(i.price)} • GST ${i.gst}%", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                    Text(rs(i.price * q), fontWeight = FontWeight.Bold, color = cs.primary)
                                }
                                Stepper(q, { if (q > 1) bill[i.code] = i to q - 1 else bill.remove(i.code) }, { bill[i.code] = i to q + 1 })
                            }
                        }
                    }
                }
            }
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                colors = CardDefaults.cardColors(containerColor = cs.surface), elevation = CardDefaults.cardElevation(8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SumRow("Taxable value", rs(base))
                    SumRow("CGST", rs(tax / 2))
                    SumRow("SGST", rs(tax / 2))
                    if (disc > 0) SumRow("Discount", "-" + rs(disc))
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    SumRow("Total", rs(total), true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(payMode + (if (customer.isNotBlank()) " • $customer" else ""), Modifier.weight(1f), color = cs.onSurfaceVariant)
                        TextButton({ showDetails = true }) { Text("Bill details") }
                    }
                    Button({
                        if (lines.isNotEmpty()) {
                            val p = ctx.getSharedPreferences("biz", 0)
                            val n = p.getInt("counter", 0) + 1
                            p.edit().putInt("counter", n).apply()
                            val biz = loadBiz(ctx)
                            val inv = Invoice("${biz.prefix}-${n.toString().padStart(4, '0')}",
                                SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.getDefault()).format(Date()),
                                customer.trim(), lines, disc, payMode, payMode != "Credit", phone.trim())
                            invs.add(0, inv); saveInv(ctx, invs); makePdf(ctx, inv, biz)
                            bill.values.forEach { (i, q) ->
                                val ix = catalog.indexOfFirst { it.code == i.code }
                                if (ix >= 0) catalog[ix] = catalog[ix].copy(stock = maxOf(0, catalog[ix].stock - q))
                            }
                            saveItems(ctx, catalog)
                            bill.clear(); customer = ""; phone = ""; discount = ""; payMode = "Cash"; onDone(inv.no)
                        }
                    }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) {
                        Text("Generate invoice PDF", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    if (showDetails) DetailsDialog(customer, { customer = it }, phone, { phone = it }, discount, { discount = it },
        payMode, { payMode = it }, { showDetails = false })
    if (showSearch) {
        var sq by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest = { showSearch = false }, title = { Text("Find item") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    F("Name or code", sq, { sq = it })
                    LazyColumn(Modifier.heightIn(max = 280.dp)) {
                        items(catalog.filter { sq.isBlank() || it.name.contains(sq, true) || it.code.contains(sq, true) }.take(30),
                            key = { it.code }) { m ->
                            Row(Modifier.fillMaxWidth().clickable { pending = m; showSearch = false }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Thumb(m)
                                Column(Modifier.weight(1f)) {
                                    Text("${m.name} ${m.size}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(rs(m.price), fontWeight = FontWeight.Bold, color = cs.primary)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ showSearch = false }) { Text("Close") } })
    }
    pending?.let { i ->
        val bmp = remember(i.code) { if (i.image.isNotEmpty()) BitmapFactory.decodeFile(i.image) else null }
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Confirm item") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Card(shape = MaterialTheme.shapes.large) {
                        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(220.dp), contentScale = ContentScale.Crop)
                        else Box(Modifier.size(220.dp), contentAlignment = Alignment.Center) { Text("(no photo saved)") }
                    }
                    Text("${i.name} ${i.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(rs(i.price), fontWeight = FontWeight.Bold, color = cs.primary)
                        PillChip("GST ${i.gst}%")
                        if (i.minStock > 0 || i.stock > 0) PillChip(if (i.stock <= 0) "Out of stock" else "Stock ${i.stock}", i.stock <= i.minStock)
                    }
                }
            },
            confirmButton = {
                Button({ bill[i.code] = i to ((bill[i.code]?.second ?: 0) + 1); pending = null }) { Text("Add to bill") }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } })
    }
}

@Composable
fun InvoiceList(invs: MutableList<Invoice>, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    Page("Invoices", onBack) { pad ->
        if (invs.isEmpty()) {
            Box(Modifier.padding(pad).fillMaxSize()) { EmptyState(Icons.Default.Description, "No invoices yet.\nGenerate one from New bill.") }
        } else {
            LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                items(invs.toList(), key = { it.no }) { inv ->
                    SoftCard(Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable { onOpen(inv.no) }) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Avatar(inv.customer.ifBlank { "W" })
                            Column(Modifier.weight(1f)) {
                                Text(inv.no, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(inv.customer.ifBlank { "Walk-in customer" }, color = cs.onSurfaceVariant)
                                Text(inv.date, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(rs(totals(inv.lines, inv.discount).third), fontWeight = FontWeight.Bold, color = cs.primary)
                                PillChip(if (inv.paid) inv.payMode else "UNPAID", !inv.paid)
                            }
                            IconButton({
                                invs.remove(inv); saveInv(ctx, invs)
                                File(File(ctx.filesDir, "invoices"), inv.no + ".pdf").delete()
                            }) { Icon(Icons.Default.Delete, "Delete", tint = cs.error) }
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
    val cs = MaterialTheme.colorScheme
    val start = invs.firstOrNull { it.no == no }
    if (start == null) {
        Page("Invoice", onBack) { pad -> Text("Invoice not found", Modifier.padding(pad).padding(16.dp)) }
        return
    }
    var customer by remember(no) { mutableStateOf(start.customer) }
    var phone by remember(no) { mutableStateOf(start.phone) }
    var discount by remember(no) { mutableStateOf(if (start.discount > 0) start.discount.toString() else "") }
    var payMode by remember(no) { mutableStateOf(start.payMode) }
    var showDetails by remember { mutableStateOf(false) }
    val lines = remember(no) { mutableStateListOf<Line>().apply { addAll(start.lines) } }
    var editIdx by remember { mutableStateOf(-1) }
    val gross = lines.sumOf { it.price * it.qty }
    val disc = (discount.toDoubleOrNull() ?: 0.0).coerceIn(0.0, gross)
    fun current() = Invoice(no, start.date, customer.trim(), lines.toList(), disc, payMode, payMode != "Credit", phone.trim())
    fun persist(): File {
        val inv = current()
        val i = invs.indexOfFirst { it.no == no }
        if (i >= 0) invs[i] = inv
        saveInv(ctx, invs)
        return makePdf(ctx, inv, loadBiz(ctx))
    }
    val (b, tx, tot) = totals(lines.toList(), disc)
    Page("Invoice $no", onBack) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(customer.ifBlank { "Walk-in customer" }, fontWeight = FontWeight.SemiBold)
                    Text(payMode + " • " + (if (payMode == "Credit") "UNPAID" else "PAID"), style = MaterialTheme.typography.bodySmall,
                        color = if (payMode == "Credit") cs.error else cs.onSurfaceVariant)
                }
                OutlinedButton({ showDetails = true }, shape = MaterialTheme.shapes.medium) { Text("Edit details") }
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 12.dp)) {
                items(lines.indices.toList()) { idx ->
                    val l = lines[idx]
                    SoftCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${l.name} ${l.size}", fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${l.qty} × ${rs(l.price)} • GST ${l.gst}%", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                                Text(rs(l.price * l.qty), fontWeight = FontWeight.Bold, color = cs.primary)
                            }
                            IconButton({ editIdx = idx }) { Icon(Icons.Default.Edit, "Edit") }
                            IconButton({ lines.removeAt(idx) }) { Icon(Icons.Default.Delete, "Delete", tint = cs.error) }
                        }
                    }
                }
            }
            Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                colors = CardDefaults.cardColors(containerColor = cs.surface), elevation = CardDefaults.cardElevation(8.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SumRow("Taxable value", rs(b))
                    SumRow("CGST", rs(tx / 2))
                    SumRow("SGST", rs(tx / 2))
                    if (disc > 0) SumRow("Discount", "-" + rs(disc))
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    SumRow("Total", rs(tot), true)
                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton({ persist(); Toast.makeText(ctx, "Saved. PDF updated.", Toast.LENGTH_SHORT).show() },
                            Modifier.weight(1f).height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Save") }
                        Button({ printPdf(ctx, persist()) }, Modifier.weight(1f).height(52.dp),
                            shape = MaterialTheme.shapes.medium) { Text("Print/PDF") }
                        Button({ persist(); shareInvoice(ctx, current(), loadBiz(ctx)) }, Modifier.weight(1f).height(52.dp),
                            shape = MaterialTheme.shapes.medium) { Text("Share") }
                    }
                }
            }
        }
    }
    if (showDetails) DetailsDialog(customer, { customer = it }, phone, { phone = it }, discount, { discount = it },
        payMode, { payMode = it }, { showDetails = false })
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                F("Item", name, { name = it })
                F("Quantity", qty, { qty = it.filter { c -> c.isDigit() } })
                F("Price (incl. GST)", price, { price = it }, num = true)
                F("GST %", gst, { gst = it }, num = true)
            }
        },
        confirmButton = {
            Button({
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
    var upi by remember { mutableStateOf(b0.upi) }
    Page("Invoice template", onBack) { pad ->
        Column(Modifier.padding(pad).padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Business details", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    F("Business name", name, { name = it })
                    F("Address", addr, { addr = it })
                    F("GSTIN", gstin, { gstin = it })
                    F("Phone", phone, { phone = it })
                }
            }
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Invoice layout", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    F("Invoice number prefix", prefix, { prefix = it.filter { c -> c.isLetterOrDigit() } })
                    F("Footer / terms", footer, { footer = it })
                    F("UPI ID (adds a pay QR on unpaid bills)", upi, { upi = it.trim() })
                }
            }
            Button({
                saveBiz(ctx, Biz(name.trim(), addr.trim(), gstin.trim(), phone.trim(), footer.trim(),
                    prefix.ifBlank { "INV" }, upi.trim()))
                Toast.makeText(ctx, "Template saved", Toast.LENGTH_SHORT).show()
            }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Save template", fontWeight = FontWeight.Bold) }
        }
    }
}
