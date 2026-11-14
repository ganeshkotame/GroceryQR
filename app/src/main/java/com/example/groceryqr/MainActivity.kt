package com.example.groceryqr

import android.content.Context
import android.graphics.*
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Item(val id: String, val name: String, val size: String,
                val price: Double, val gst: Double, val image: String = "")

fun payload(i: Item) = "GQR|v1|${i.id}|${i.name.replace("|", " ")}|${i.size.replace("|", " ")}|${i.price}|${i.gst}"

fun parse(s: String): Item? {
    val p = s.split("|")
    if (p.size < 7 || p[0] != "GQR") return null
    return Item(p[2], p[3], p[4], p[5].toDoubleOrNull() ?: return null, p[6].toDoubleOrNull() ?: 0.0)
}

fun qrBitmap(text: String): Bitmap {
    val n = 600
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, n, n)
    val b = Bitmap.createBitmap(n, n, Bitmap.Config.RGB_565)
    for (x in 0 until n) for (y in 0 until n) b.setPixel(x, y, if (m[x, y]) Color.BLACK else Color.WHITE)
    return b
}

fun loadItems(ctx: Context): List<Item> = try {
    val a = JSONArray(File(ctx.filesDir, "items.json").readText())
    (0 until a.length()).map {
        val o = a.getJSONObject(it)
        Item(o.getString("id"), o.getString("name"), o.getString("size"),
            o.getDouble("price"), o.getDouble("gst"), o.optString("image"))
    }
} catch (e: Exception) { emptyList() }

fun saveItems(ctx: Context, l: List<Item>) {
    val a = JSONArray()
    l.forEach {
        a.put(JSONObject().put("id", it.id).put("name", it.name).put("size", it.size)
            .put("price", it.price).put("gst", it.gst).put("image", it.image))
    }
    File(ctx.filesDir, "items.json").writeText(a.toString())
}

fun money(d: Double) = "₹" + String.format("%.2f", d)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun App() {
    val ctx = LocalContext.current
    var tab by remember { mutableStateOf(0) }
    val items = remember { mutableStateListOf<Item>().apply { addAll(loadItems(ctx)) } }
    val bill = remember { mutableStateMapOf<String, Pair<Item, Int>>() }
    Scaffold(
        topBar = { TopAppBar(title = { Text(if (tab == 0) "Items & QR" else "Scan & Bill") }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                    icon = { Icon(Icons.Default.List, null) }, label = { Text("Items") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                    icon = { Icon(Icons.Default.QrCodeScanner, null) }, label = { Text("Billing") })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad)) {
            if (tab == 0) ItemsScreen(items) else BillScreen(items, bill)
        }
    }
}

@Composable
fun ItemsScreen(items: MutableList<Item>) {
    val ctx = LocalContext.current
    var editing by remember { mutableStateOf<Item?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var qrFor by remember { mutableStateOf<Item?>(null) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().padding(8.dp)) {
            items(items, key = { it.id }) { it ->
                Card(Modifier.fillMaxWidth().padding(4.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(it.name, style = MaterialTheme.typography.titleMedium)
                            Text("${it.size} • ${money(it.price)} • GST ${it.gst}%")
                        }
                        IconButton(onClick = { qrFor = it }) { Icon(Icons.Default.QrCode, "QR") }
                        IconButton(onClick = { editing = it; isNew = false }) { Icon(Icons.Default.Edit, "Edit") }
                        IconButton(onClick = { items.remove(it); saveItems(ctx, items) }) { Icon(Icons.Default.Delete, "Delete") }
                    }
                }
            }
        }
        FloatingActionButton(onClick = {
            editing = Item("I" + System.currentTimeMillis().toString(36), "", "", 0.0, 5.0); isNew = true
        }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) { Icon(Icons.Default.Add, "Add") }
    }
    editing?.let { cur ->
        ItemDialog(cur, onDismiss = { editing = null }) { saved ->
            val idx = items.indexOfFirst { it.id == saved.id }
            if (idx >= 0) items[idx] = saved else items.add(saved)
            saveItems(ctx, items); editing = null
            if (isNew) qrFor = saved
        }
    }
    qrFor?.let { i ->
        AlertDialog(onDismissRequest = { qrFor = null },
            confirmButton = { TextButton({ qrFor = null }) { Text("Close") } },
            title = { Text("${i.name} ${i.size}") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Image(qrBitmap(payload(i)).asImageBitmap(), "QR", Modifier.size(260.dp))
                    Text("${money(i.price)} • GST ${i.gst}%")
                    Text("Screenshot or print this QR for all packets of this item.",
                        style = MaterialTheme.typography.bodySmall)
                }
            })
    }
}

@Composable
fun ItemDialog(cur: Item, onDismiss: () -> Unit, onSave: (Item) -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(cur.name) }
    var size by remember { mutableStateOf(cur.size) }
    var price by remember { mutableStateOf(if (cur.price == 0.0) "" else cur.price.toString()) }
    var gst by remember { mutableStateOf(cur.gst.toString()) }
    var image by remember { mutableStateOf(cur.image) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) try {
            val f = File(ctx.filesDir, cur.id + ".jpg")
            ctx.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            image = f.absolutePath
        } catch (e: Exception) { }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Item details") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true)
                OutlinedTextField(size, { size = it }, label = { Text("Size / weight (e.g. 1 kg)") }, singleLine = true)
                OutlinedTextField(price, { price = it }, label = { Text("Price (incl. GST)") }, singleLine = true)
                OutlinedTextField(gst, { gst = it }, label = { Text("GST %") }, singleLine = true)
                Button({ picker.launch("image/*") }) { Text(if (image.isEmpty()) "Add photo" else "Change photo") }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val p = price.toDoubleOrNull()
                if (name.isNotBlank() && p != null)
                    onSave(Item(cur.id, name.trim(), size.trim(), p, gst.toDoubleOrNull() ?: 0.0, image))
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}

@Composable
fun BillScreen(items: List<Item>, bill: MutableMap<String, Pair<Item, Int>>) {
    var pending by remember { mutableStateOf<Item?>(null) }
    var msg by remember { mutableStateOf("") }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@rememberLauncherForActivityResult
        val fromQr = parse(text)
        if (fromQr == null) { msg = "Not a valid grocery QR"; return@rememberLauncherForActivityResult }
        pending = items.firstOrNull { it.id == fromQr.id } ?: fromQr
        msg = ""
    }
    var total = 0.0; var base = 0.0
    bill.values.forEach { (i, q) ->
        val line = i.price * q; total += line; base += line / (1 + i.gst / 100)
    }
    val tax = total - base
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Button({ scanner.launch(ScanOptions().setPrompt("Scan item QR").setBeepEnabled(true).setOrientationLocked(false)) },
            Modifier.fillMaxWidth()) { Text("Scan item") }
        if (msg.isNotEmpty()) Text(msg, color = MaterialTheme.colorScheme.error)
        LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp)) {
            items(bill.values.toList(), key = { it.first.id }) { (i, q) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${i.name} ${i.size}")
                        Text("$q × ${money(i.price)} (GST ${i.gst}%)", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(money(i.price * q))
                    IconButton({ if (q > 1) bill[i.id] = i to q - 1 else bill.remove(i.id) }) { Icon(Icons.Default.Remove, "less") }
                    IconButton({ bill[i.id] = i to q + 1 }) { Icon(Icons.Default.Add, "more") }
                }
                HorizontalDivider()
            }
        }
        Text("Taxable value: ${money(base)}")
        Text("CGST: ${money(tax / 2)}")
        Text("SGST: ${money(tax / 2)}")
        Text("Total: ${money(total)}", style = MaterialTheme.typography.headlineSmall)
        OutlinedButton({ bill.clear() }, Modifier.fillMaxWidth()) { Text("New bill") }
    }
    pending?.let { i ->
        val bmp = remember(i.id) { if (i.image.isNotEmpty()) BitmapFactory.decodeFile(i.image) else null }
        AlertDialog(onDismissRequest = { pending = null },
            title = { Text("Confirm item") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(220.dp))
                    else Text("(no photo saved)")
                    Text("${i.name} ${i.size}", style = MaterialTheme.typography.titleMedium)
                    Text("${money(i.price)} • GST ${i.gst}%")
                }
            },
            confirmButton = {
                TextButton({ bill[i.id] = i to ((bill[i.id]?.second ?: 0) + 1); pending = null }) { Text("Add to bill") }
            },
            dismissButton = { TextButton({ pending = null }) { Text("Cancel") } })
    }
}
