package com.example.groceryqr

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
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
import androidx.compose.ui.res.painterResource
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
                val stock: Int = 0, val minStock: Int = 0,
                val expiry: String = "", val hsn: String = "")
data class Line(val name: String, val size: String, val qty: Int, val price: Double, val gst: Double, val hsn: String = "")
data class Invoice(val no: String, val date: String, val customer: String, val lines: List<Line>,
                   val discount: Double = 0.0, val payMode: String = "Cash", val paid: Boolean = true, val phone: String = "", val custGstin: String = "")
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
            o.optInt("stock", 0), o.optInt("minStock", 0),
            o.optString("expiry", ""), o.optString("hsn", ""))
    }
} catch (e: Exception) { emptyList() }

fun saveItems(ctx: Context, l: List<Item>) {
    val a = JSONArray()
    l.forEach {
        a.put(JSONObject().put("code", it.code).put("name", it.name).put("size", it.size)
            .put("price", it.price).put("gst", it.gst).put("image", it.image).put("stock", it.stock).put("minStock", it.minStock)
            .put("expiry", it.expiry).put("hsn", it.hsn))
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
                Line(x.getString("name"), x.getString("size"), x.getInt("qty"), x.getDouble("price"), x.getDouble("gst"), x.optString("hsn", ""))
            },
            o.optDouble("discount", 0.0), o.optString("payMode", "Cash"), o.optBoolean("paid", true), o.optString("phone", ""), o.optString("custGstin", ""))
    }
} catch (e: Exception) { emptyList() }

fun saveInv(ctx: Context, l: List<Invoice>) {
    val a = JSONArray()
    l.forEach { inv ->
        val ls = JSONArray()
        inv.lines.forEach { ls.put(JSONObject().put("name", it.name).put("size", it.size).put("qty", it.qty).put("price", it.price).put("gst", it.gst).put("hsn", it.hsn)) }
        a.put(JSONObject().put("no", inv.no).put("date", inv.date).put("customer", inv.customer).put("lines", ls)
            .put("discount", inv.discount).put("payMode", inv.payMode).put("paid", inv.paid).put("phone", inv.phone).put("custGstin", inv.custGstin))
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

fun daysToExpiry(s: String): Int? {
    if (s.isBlank()) return null
    return try {
        val f = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault()); f.isLenient = false
        val d = f.parse(s.trim()) ?: return null
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        ((d.time - cal.timeInMillis) / 86400000L).toInt()
    } catch (e: Exception) { null }
}

fun expiryChip(s: String): Pair<String, Boolean>? {
    val d = daysToExpiry(s) ?: return null
    return when {
        d < 0 -> "EXPIRED" to true
        d <= 30 -> "Expires in ${d}d" to true
        else -> "Exp $s" to false
    }
}

// ---- Bluetooth 58mm thermal receipt (ESC/POS over Bluetooth serial)
fun needsBtPerm(ctx: Context): Boolean =
    Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED

fun receipt(inv: Invoice, biz: Biz): ByteArray {
    val w = 32
    fun ctr(s: String) = " ".repeat(maxOf(0, (w - s.length) / 2)) + s
    fun lr(l: String, r: String) = l.take(w - r.length - 1).padEnd(w - r.length) + r
    val (b, tx, tot) = totals(inv.lines, inv.discount)
    val sb = StringBuilder()
    sb.append(ctr(biz.name.ifBlank { "INVOICE" }.take(w))).append('\n')
    if (biz.addr.isNotBlank()) sb.append(ctr(biz.addr.take(w))).append('\n')
    if (biz.gstin.isNotBlank()) sb.append(ctr("GSTIN ${biz.gstin}".take(w))).append('\n')
    sb.append("-".repeat(w)).append('\n')
    sb.append("${inv.no} ${inv.date}".take(w)).append('\n')
    if (inv.customer.isNotBlank()) sb.append("To: ${inv.customer}".take(w)).append('\n')
    sb.append("-".repeat(w)).append('\n')
    inv.lines.forEach {
        sb.append("${it.name} ${it.size}".take(w)).append('\n')
        sb.append(lr("  ${it.qty} x ${fmt(it.price)}", fmt(it.price * it.qty))).append('\n')
    }
    sb.append("-".repeat(w)).append('\n')
    sb.append(lr("Taxable", fmt(b))).append('\n')
    sb.append(lr("CGST", fmt(tx / 2))).append('\n')
    sb.append(lr("SGST", fmt(tx / 2))).append('\n')
    if (inv.discount > 0) sb.append(lr("Discount", "-" + fmt(inv.discount))).append('\n')
    sb.append(lr("TOTAL", fmt(tot))).append('\n')
    sb.append(lr("Paid by", inv.payMode + (if (inv.paid) "" else " (DUE)"))).append('\n')
    sb.append("-".repeat(w)).append('\n').append(ctr(biz.footer.take(w))).append("\n\n\n\n")
    return byteArrayOf(0x1B, 0x40) + sb.toString().toByteArray(Charsets.US_ASCII)
}

fun printBt(ctx: Context, addr: String, data: ByteArray) {
    val ui = Handler(Looper.getMainLooper())
    Thread {
        var msg = "Sent to printer"
        try {
            val ad = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            val sock = ad.getRemoteDevice(addr).createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
            ad.cancelDiscovery()
            sock.connect()
            sock.outputStream.write(data); sock.outputStream.flush()
            Thread.sleep(800); sock.close()
        } catch (e: SecurityException) {
            msg = "Bluetooth permission denied"
        } catch (e: Exception) {
            msg = "Printer error: ${e.message}"
        }
        ui.post { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() }
    }.start()
}

// ---- GST reports
fun periodOk(inv: Invoice, mode: Int): Boolean {
    if (mode == 3) return true
    val f = SimpleDateFormat("dd-MM-yyyy", Locale.getDefault())
    val cal = Calendar.getInstance(); cal.add(Calendar.MONTH, -1)
    val d = inv.date
    return when (mode) {
        0 -> d.startsWith(f.format(Date()))
        1 -> d.length >= 10 && d.substring(3, 10) == f.format(Date()).substring(3)
        else -> d.length >= 10 && d.substring(3, 10) == f.format(cal.time).substring(3)
    }
}

fun rateSummary(list: List<Invoice>): List<Triple<Double, Double, Double>> {
    val m = sortedMapOf<Double, DoubleArray>()
    list.forEach { inv ->
        val t = inv.lines.sumOf { it.price * it.qty }
        val d = inv.discount.coerceIn(0.0, t); val f = if (t > 0) (t - d) / t else 1.0
        inv.lines.forEach { l ->
            val x = l.price * l.qty; val base = x / (1 + l.gst / 100)
            val a = m.getOrPut(l.gst) { DoubleArray(2) }
            a[0] += base * f; a[1] += (x - base) * f
        }
    }
    return m.map { Triple(it.key, it.value[0], it.value[1]) }
}

fun reportCsv(list: List<Invoice>): String {
    val sb = StringBuilder("GST rate summary\nRate %,Taxable value,CGST,SGST,Total tax\n")
    rateSummary(list).forEach { (r, tx, tax) -> sb.append("${fmt(r)},${fmt(tx)},${fmt(tax / 2)},${fmt(tax / 2)},${fmt(tax)}\n") }
    sb.append("\nInvoices\nInvoice no,Date,Customer,Customer GSTIN,Type,Taxable value,CGST,SGST,Total,Payment,Status\n")
    list.forEach { inv ->
        val (b, tx, tot) = totals(inv.lines, inv.discount)
        sb.append("${inv.no},${inv.date},\"${inv.customer.replace("\"", "'")}\",${inv.custGstin},")
        sb.append("${if (inv.custGstin.isBlank()) "B2C" else "B2B"},${fmt(b)},${fmt(tx / 2)},${fmt(tx / 2)},${fmt(tot)},")
        sb.append("${inv.payMode},${if (inv.paid) "Paid" else "Unpaid"}\n")
    }
    return sb.toString()
}

fun reportPdf(ctx: Context, list: List<Invoice>, title: String, biz: Biz): File {
    val rows = ArrayList<String>()
    rows.add(biz.name.ifBlank { "GST summary" } + "   GSTIN: " + biz.gstin)
    rows.add("GST report - $title"); rows.add("")
    rows.add(String.format(Locale.US, "%-6s %10s %10s %10s %10s", "Rate%", "Taxable", "CGST", "SGST", "Tax"))
    rateSummary(list).forEach { (r, tx, tax) ->
        rows.add(String.format(Locale.US, "%-6.1f %10.2f %10.2f %10.2f %10.2f", r, tx, tax / 2, tax / 2, tax))
    }
    val all = list.map { totals(it.lines, it.discount) }
    val tt = all.sumOf { it.second }
    rows.add(String.format(Locale.US, "%-6s %10.2f %10.2f %10.2f %10.2f", "TOTAL", all.sumOf { it.first }, tt / 2, tt / 2, tt))
    rows.add("")
    rows.add(String.format(Locale.US, "%-12s %-11s %-18s %-15s %9s %s", "Invoice", "Date", "Customer", "GSTIN", "Total", "Status"))
    list.forEach { inv ->
        rows.add(String.format(Locale.US, "%-12s %-11s %-18s %-15s %9.2f %s", inv.no, inv.date.take(10),
            inv.customer.take(18), inv.custGstin.take(15), totals(inv.lines, inv.discount).third, if (inv.paid) "Paid" else "Unpaid"))
    }
    val doc = PdfDocument()
    val p = Paint(Paint.ANTI_ALIAS_FLAG); p.typeface = Typeface.MONOSPACE; p.textSize = 8.5f; p.color = Color.BLACK
    val per = 60; val pages = maxOf(1, (rows.size + per - 1) / per)
    for (pg in 0 until pages) {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, pg + 1).create())
        page.canvas.drawColor(Color.WHITE)
        for (k in 0 until per) {
            val idx = pg * per + k
            if (idx < rows.size) page.canvas.drawText(rows[idx], 30f, 40f + k * 12f, p)
        }
        doc.finishPage(page)
    }
    val f = File(File(ctx.filesDir, "invoices").apply { mkdirs() }, "gst_report.pdf")
    f.outputStream().use { doc.writeTo(it) }; doc.close()
    return f
}

// ---- backup / restore
fun backupJson(ctx: Context): String {
    val b = loadBiz(ctx)
    return JSONObject().put("version", 1).put("items", rd(ctx, "barcode_items.json")).put("invoices", rd(ctx, "invoices.json"))
        .put("counter", ctx.getSharedPreferences("biz", 0).getInt("counter", 0))
        .put("biz", JSONObject().put("name", b.name).put("addr", b.addr).put("gstin", b.gstin).put("phone", b.phone)
            .put("footer", b.footer).put("prefix", b.prefix).put("upi", b.upi)).toString()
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
    if (inv.custGstin.isNotBlank()) t("Customer GSTIN: ${inv.custGstin}", 30f, 119f, 10f)
    var y = 142f
    c.drawLine(30f, y - 14f, 565f, y - 14f, p)
    t("#", 30f, y, bold = true); t("Item", 50f, y, bold = true)
    t("Qty", 330f, y, bold = true, right = true); t("Rate", 390f, y, bold = true, right = true)
    t("GST%", 440f, y, bold = true, right = true); t("Amount", 565f, y, bold = true, right = true)
    y += 6f; c.drawLine(30f, y, 565f, y, p); y += 16f
    chunk.forEachIndexed { k, l ->
        t("${startNo + k + 1}", 30f, y); t(("${l.name} ${l.size}" + (if (l.hsn.isNotBlank()) " [HSN ${l.hsn}]" else "")).take(46), 50f, y)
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
                  gstin: String, onGstin: (String) -> Unit, discount: String, onDiscount: (String) -> Unit, payMode: String, onPay: (String) -> Unit,
                  onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Bill details") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                F("Customer name", customer, onCustomer)
                F("Customer phone (for WhatsApp)", phone, { onPhone(it.filter { c -> c.isDigit() }) }, num = true)
                F("Customer GSTIN (for B2B bills)", gstin, { onGstin(it.uppercase().filter { c -> c.isLetterOrDigit() }) })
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
        "reports" -> ReportsScreen(invs) { screen = "home" }
        "backup" -> BackupScreen(catalog, invs) { screen = "home" }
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
    val expiring = catalog.count { (daysToExpiry(it.expiry) ?: 999) <= 30 }
    val ctx = LocalContext.current
    val biz = remember { loadBiz(ctx) }
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().background(cs.background).verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth()
            .background(cs.primary, RoundedCornerShape(bottomStart = 28.dp, bottomEnd = 28.dp))
            .padding(24.dp, 32.dp, 24.dp, 28.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Image(painterResource(R.drawable.gallamate_logo), "GallaMate logo",
                Modifier.size(84.dp).clip(RoundedCornerShape(20.dp)).background(UiColor.White))
            Column {
                Text(biz.name.ifBlank { "GallaMate" }, style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold, color = cs.onPrimary)
                Text("Barcode billing and GST invoices", color = cs.onPrimary.copy(alpha = 0.8f))
            }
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Stat("Expiring / expired", expiring.toString(), Modifier.weight(1f))
                Stat("Invoices", invs.size.toString(), Modifier.weight(1f))
            }
        }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("Barcodes", "${catalog.size} items, labels", Icons.Default.QrCode, Modifier.weight(1f)) { go("barcodes") }
                Tile("New bill", "Scan and invoice", Icons.Default.QrCodeScanner, Modifier.weight(1f)) { go("bill") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("Invoices", "View, edit, print", Icons.Default.Description, Modifier.weight(1f)) { go("invoices") }
                Tile("Settings", "Template, printer", Icons.Default.Settings, Modifier.weight(1f)) { go("settings") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Tile("GST reports", "Summary, CSV, PDF", Icons.Default.Assessment, Modifier.weight(1f)) { go("reports") }
                Tile("Backup", "Save / restore data", Icons.Default.Backup, Modifier.weight(1f)) { go("backup") }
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
                                expiryChip(itm.expiry)?.let { PillChip(it.first, it.second) }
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
    var expiry by remember { mutableStateOf(cur.expiry) }
    var hsn by remember { mutableStateOf(cur.hsn) }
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
                F("Expiry date dd-MM-yyyy (optional)", expiry, { expiry = it })
                F("HSN code (optional)", hsn, { hsn = it.filter { c -> c.isDigit() } })
                OutlinedButton({ picker.launch("image/*") }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp))
                    Text(if (image.isEmpty()) "Add photo" else "Change photo")
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val p = price.toDoubleOrNull()
                if (expiry.isNotBlank() && daysToExpiry(expiry) == null)
                    Toast.makeText(ctx, "Expiry must look like 31-12-2026", Toast.LENGTH_SHORT).show()
                else if (name.isNotBlank() && p != null && code.isNotBlank())
                    onSave(Item(code, name.trim(), size.trim(), p, gst.toDoubleOrNull() ?: 0.0, image,
                        stock.toIntOrNull() ?: 0, minStock.toIntOrNull() ?: 0, expiry.trim(), hsn))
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
    var gstin by remember { mutableStateOf("") }
    var discount by remember { mutableStateOf("") }
    var payMode by remember { mutableStateOf("Cash") }
    var showDetails by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents?.trim() ?: return@rememberLauncherForActivityResult
        val f = catalog.firstOrNull { it.code == text }
        if (f == null) msg = "Barcode $text is not in your items" else { pending = f; msg = "" }
    }
    val lines = bill.values.map { (i, q) -> Line(i.name, i.size, q, i.price, i.gst, i.hsn) }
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
                                customer.trim(), lines, disc, payMode, payMode != "Credit", phone.trim(), gstin.trim())
                            invs.add(0, inv); saveInv(ctx, invs); makePdf(ctx, inv, biz)
                            bill.values.forEach { (i, q) ->
                                val ix = catalog.indexOfFirst { it.code == i.code }
                                if (ix >= 0) catalog[ix] = catalog[ix].copy(stock = maxOf(0, catalog[ix].stock - q))
                            }
                            saveItems(ctx, catalog)
                            bill.clear(); customer = ""; phone = ""; gstin = ""; discount = ""; payMode = "Cash"; onDone(inv.no)
                        }
                    }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) {
                        Text("Generate invoice PDF", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
    if (showDetails) DetailsDialog(customer, { customer = it }, phone, { phone = it }, gstin, { gstin = it }, discount, { discount = it },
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
                    expiryChip(i.expiry)?.let { PillChip(it.first, it.second) }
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
    var gstin by remember(no) { mutableStateOf(start.custGstin) }
    var discount by remember(no) { mutableStateOf(if (start.discount > 0) start.discount.toString() else "") }
    var payMode by remember(no) { mutableStateOf(start.payMode) }
    var showDetails by remember { mutableStateOf(false) }
    val lines = remember(no) { mutableStateListOf<Line>().apply { addAll(start.lines) } }
    var editIdx by remember { mutableStateOf(-1) }
    val gross = lines.sumOf { it.price * it.qty }
    val disc = (discount.toDoubleOrNull() ?: 0.0).coerceIn(0.0, gross)
    fun current() = Invoice(no, start.date, customer.trim(), lines.toList(), disc, payMode, payMode != "Credit", phone.trim(), gstin.trim())
    fun persist(): File {
        val inv = current()
        val i = invs.indexOfFirst { it.no == no }
        if (i >= 0) invs[i] = inv
        saveInv(ctx, invs)
        return makePdf(ctx, inv, loadBiz(ctx))
    }
    fun btPrint() {
        val addr = ctx.getSharedPreferences("biz", 0).getString("btAddr", "") ?: ""
        if (addr.isBlank()) {
            Toast.makeText(ctx, "Choose a Bluetooth printer in Settings first", Toast.LENGTH_LONG).show()
        } else {
            persist()
            printBt(ctx, addr, receipt(current(), loadBiz(ctx)))
        }
    }
    val btPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) btPrint() else Toast.makeText(ctx, "Bluetooth permission is needed to print", Toast.LENGTH_LONG).show()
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
                            Modifier.weight(1f).height(48.dp), shape = MaterialTheme.shapes.medium) { Text("Save") }
                        Button({ printPdf(ctx, persist()) }, Modifier.weight(1f).height(48.dp),
                            shape = MaterialTheme.shapes.medium) { Text("Print / PDF") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ persist(); shareInvoice(ctx, current(), loadBiz(ctx)) }, Modifier.weight(1f).height(48.dp),
                            shape = MaterialTheme.shapes.medium) { Text("Share") }
                        Button({
                            if (needsBtPerm(ctx)) { btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT) } else { btPrint() }
                        }, Modifier.weight(1f).height(48.dp), shape = MaterialTheme.shapes.medium) { Text("Bluetooth print") }
                    }
                }
            }
        }
    }
    if (showDetails) DetailsDialog(customer, { customer = it }, phone, { phone = it }, gstin, { gstin = it }, discount, { discount = it },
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
                if (q != null && q > 0 && p != null) onSave(l.copy(name = name.trim(), qty = q, price = p, gst = gst.toDoubleOrNull() ?: 0.0))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val prefs = remember { ctx.getSharedPreferences("biz", 0) }
    val b0 = remember { loadBiz(ctx) }
    var name by remember { mutableStateOf(b0.name) }
    var addr by remember { mutableStateOf(b0.addr) }
    var gstin by remember { mutableStateOf(b0.gstin) }
    var phone by remember { mutableStateOf(b0.phone) }
    var footer by remember { mutableStateOf(b0.footer) }
    var prefix by remember { mutableStateOf(b0.prefix) }
    var upi by remember { mutableStateOf(b0.upi) }
    var btName by remember { mutableStateOf(prefs.getString("btName", "") ?: "") }
    var showBt by remember { mutableStateOf(false) }
    val btPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showBt = true else Toast.makeText(ctx, "Bluetooth permission is needed to find your printer", Toast.LENGTH_LONG).show()
    }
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
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Bluetooth receipt printer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(if (btName.isBlank()) "No printer selected" else btName, color = cs.onSurfaceVariant)
                    OutlinedButton({
                        if (needsBtPerm(ctx)) { btPerm.launch(Manifest.permission.BLUETOOTH_CONNECT) } else { showBt = true }
                    }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) { Text("Choose paired printer") }
                    Text("Pair your 58 mm thermal printer in Android Bluetooth settings first.",
                        style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
            Button({
                saveBiz(ctx, Biz(name.trim(), addr.trim(), gstin.trim(), phone.trim(), footer.trim(),
                    prefix.ifBlank { "INV" }, upi.trim()))
                Toast.makeText(ctx, "Template saved", Toast.LENGTH_SHORT).show()
            }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Save template", fontWeight = FontWeight.Bold) }
        }
    }
    if (showBt) {
        val devs = remember {
            try { (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter.bondedDevices.toList() }
            catch (e: Exception) { emptyList<BluetoothDevice>() }
        }
        AlertDialog(onDismissRequest = { showBt = false }, title = { Text("Paired devices") },
            text = {
                if (devs.isEmpty()) Text("No paired devices found. Pair your printer in Bluetooth settings, then try again.")
                else LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    items(devs, key = { it.address }) { d ->
                        val nm = try { d.name ?: d.address } catch (e: SecurityException) { d.address }
                        Text(nm, Modifier.fillMaxWidth().clickable {
                            prefs.edit().putString("btAddr", d.address).putString("btName", nm).apply()
                            btName = nm; showBt = false
                        }.padding(vertical = 12.dp))
                    }
                }
            },
            confirmButton = { TextButton({ showBt = false }) { Text("Close") } })
    }
}

@Composable
fun ReportsScreen(invs: List<Invoice>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var mode by remember { mutableStateOf(1) }
    val names = listOf("Today", "This month", "Last month", "All")
    val list = invs.filter { periodOk(it, mode) }
    val all = list.map { totals(it.lines, it.discount) }
    val taxable = all.sumOf { it.first }
    val tax = all.sumOf { it.second }
    val total = all.sumOf { it.third }
    var csv by remember { mutableStateOf("") }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri: Uri? ->
        if (uri != null) try {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(csv.toByteArray()) }
            Toast.makeText(ctx, "Report saved", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(ctx, "Could not save the file", Toast.LENGTH_SHORT).show() }
    }
    Page("GST reports", onBack) { pad ->
        Column(Modifier.padding(pad).padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEachIndexed { i, n -> SelChip(n, mode == i) { mode = i } }
            }
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("${list.size} invoices", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    SumRow("Taxable value", rs(taxable))
                    SumRow("CGST", rs(tax / 2))
                    SumRow("SGST", rs(tax / 2))
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    SumRow("Total (incl. GST)", rs(total), true)
                }
            }
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("By GST rate", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    val rows = rateSummary(list)
                    if (rows.isEmpty()) Text("No sales in this period")
                    rows.forEach { (r, tx, tt) ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${fmt(r)}%", fontWeight = FontWeight.SemiBold)
                            Text("Taxable ${rs(tx)}  •  Tax ${rs(tt)}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Button({
                csv = reportCsv(list)
                saver.launch("gst_report_" + names[mode].replace(" ", "_") + ".csv")
            }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Export CSV (Excel)") }
            OutlinedButton({ printPdf(ctx, reportPdf(ctx, list, names[mode], loadBiz(ctx))) },
                Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Print / Save PDF") }
            Text("A summary for your records and your accountant. It is not the official GST portal filing format.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun BackupScreen(catalog: MutableList<Item>, invs: MutableList<Invoice>, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var json by remember { mutableStateOf("") }
    var askRestore by remember { mutableStateOf(false) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri != null) try {
            ctx.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            Toast.makeText(ctx, "Backup saved", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(ctx, "Could not save the backup", Toast.LENGTH_SHORT).show() }
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) try {
            val text = ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            val o = JSONObject(text)
            val items = o.getJSONArray("items"); val invoices = o.getJSONArray("invoices"); val b = o.getJSONObject("biz")
            wr(ctx, "barcode_items.json", items); wr(ctx, "invoices.json", invoices)
            saveBiz(ctx, Biz(b.optString("name"), b.optString("addr"), b.optString("gstin"), b.optString("phone"),
                b.optString("footer"), b.optString("prefix", "INV"), b.optString("upi")))
            ctx.getSharedPreferences("biz", 0).edit().putInt("counter", o.optInt("counter", 0)).apply()
            catalog.clear(); catalog.addAll(loadItems(ctx)); invs.clear(); invs.addAll(loadInv(ctx))
            Toast.makeText(ctx, "Restored ${catalog.size} items and ${invs.size} invoices", Toast.LENGTH_LONG).show()
        } catch (e: Exception) { Toast.makeText(ctx, "That is not a valid backup file", Toast.LENGTH_LONG).show() }
    }
    Page("Backup and restore", onBack) { pad ->
        Column(Modifier.padding(pad).padding(12.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SoftCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${catalog.size} items, ${invs.size} invoices", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Save all items, invoices and your template into one file. Send it to another phone (WhatsApp, Drive, email) " +
                        "and restore it there to share the same data. Item photos stay on the phone and are not included.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Button({
                json = backupJson(ctx)
                saver.launch("grocery_backup_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".json")
            }, Modifier.fillMaxWidth().height(52.dp), shape = MaterialTheme.shapes.medium) { Text("Save backup file") }
            OutlinedButton({ askRestore = true }, Modifier.fillMaxWidth().height(52.dp),
                shape = MaterialTheme.shapes.medium) { Text("Restore from backup file") }
        }
    }
    if (askRestore) {
        AlertDialog(onDismissRequest = { askRestore = false }, title = { Text("Replace current data?") },
            text = { Text("Restoring replaces the items, invoices and template on this phone with the ones in the backup file.") },
            confirmButton = { Button({ askRestore = false; opener.launch(arrayOf("*/*")) }) { Text("Choose file") } },
            dismissButton = { TextButton({ askRestore = false }) { Text("Cancel") } })
    }
}
