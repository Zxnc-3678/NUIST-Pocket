package cn.nuist.pocket

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import cn.nuist.pocket.data.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.io.File
import kotlinx.coroutines.CancellationException

internal fun qrBitmap(text: String): Bitmap {
    val grid = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 800, 800,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L, EncodeHintType.MARGIN to 2))
    val pixels = IntArray(grid.width * grid.height) { index ->
        if (grid[index % grid.width, index / grid.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
    }
    return Bitmap.createBitmap(pixels, grid.width, grid.height, Bitmap.Config.ARGB_8888)
}

class ShareTimetableActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val preferences = remember { AppPreferences(this) }
            var own by remember { mutableStateOf<WidgetSchedule?>(null) }
            val store = remember { getSharedPreferences("shared_timetable", MODE_PRIVATE) }
            var received by remember { mutableStateOf<WidgetSchedule?>(null) }
            var invalidSavedShare by remember { mutableStateOf(false) }
            var receivedName by remember { mutableStateOf("") }
            var loading by remember { mutableStateOf(true) }
            var generating by remember { mutableStateOf(false) }
            var shareMessage by remember { mutableStateOf("") }
            LaunchedEffect(Unit) {
                own = withContext(Dispatchers.IO) {
                    try { loadLocalSchedule(this@ShareTimetableActivity) } catch (_: Exception) { null }
                }
                val saved = withContext(Dispatchers.IO) {
                    val values = store.all
                    val payload = values["payload"] as? String
                    Triple(payload?.let(::readSharedTimetable), values.containsKey("payload"), (values["name"] as? String).orEmpty())
                }
                received = saved.first
                invalidSavedShare = saved.second && saved.first == null
                receivedName = saved.third
                loading = false
            }
            val collector = remember { TimetableShareCollector() }
            var progress by remember { mutableStateOf("") }
            var screen by remember { mutableStateOf("home") }
            var page by remember { mutableIntStateOf(0) }
            var frames by remember { mutableStateOf<List<String>>(emptyList()) }
            var confirmDelete by remember { mutableStateOf(false) }
            var editingName by remember { mutableStateOf(false) }
            var nameDraft by remember { mutableStateOf("") }
            val receiveScope = rememberCoroutineScope()
            var receiving by remember { mutableStateOf(false) }
            var bluetoothSend by remember { mutableStateOf(false) }
            var bluetoothInvite by remember { mutableStateOf<BluetoothInvite?>(null) }
            fun share(asFile: Boolean) {
                val schedule = own ?: return
                if (generating) return
                generating = true
                shareMessage = "正在生成…"
                receiveScope.launch {
                    try {
                        val payload = withContext(Dispatchers.Default) { encodeSharedTimetable(schedule) }
                        if (asFile) {
                            val uri = withContext(Dispatchers.IO) {
                                val folder = File(cacheDir, "timetable-share").apply { mkdirs() }
                                val file = File(folder, "NUIST-Pocket-课表.txt")
                                file.writeText(timetableShareFile(payload), Charsets.UTF_8)
                                FileProvider.getUriForFile(this@ShareTimetableActivity, "$packageName.timetable-share", file)
                            }
                            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            startActivity(Intent.createChooser(intent, "分享课表文件"))
                        } else {
                            if (payload.length > MAX_QR_PARTS * TIMETABLE_QR_PART_SIZE) {
                                shareMessage = "课表较大，请用蓝牙或文件分享。"
                                return@launch
                            }
                            frames = withContext(Dispatchers.Default) { timetableShareFrames(payload) }
                            page = 0
                            screen = "show"
                        }
                        shareMessage = ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        shareMessage = "无法生成分享，请检查课表大小和本机存储空间。"
                    } finally {
                        generating = false
                    }
                }
            }
            fun saveReceived(payload: String, schedule: WidgetSchedule) {
                store.edit().putString("payload", payload).remove("name").apply()
                received = schedule
                receivedName = ""
                invalidSavedShare = false
                progress = "课表已接收，保存在本机。"
            }
            suspend fun receiveFrame(frame: String, source: TimetableShareCollector): Boolean {
                val payload = withContext(Dispatchers.Default) { source.accept(frame) }
                progress = when {
                    source.invalid -> "这不是有效的 NUIST Pocket 课表分享。"
                    source.expired -> "分享已过期，请对方重新生成。"
                    else -> "已接收 ${source.received}/${source.total} 部分"
                }
                if (payload != null) {
                    val schedule = withContext(Dispatchers.IO) { readSharedTimetable(payload) }
                    if (schedule == null) progress = "课表内容不完整，请对方重新分享。"
                    else {
                        saveReceived(payload, schedule)
                        return true
                    }
                }
                return false
            }
            fun receive(readFrame: suspend () -> String?) {
                if (receiving) return
                receiving = true
                progress = "正在读取课表…"
                receiveScope.launch {
                    try {
                        // A picker result may be redelivered before initial loading finishes after rotation.
                        snapshotFlow { loading }.first { !it }
                        val frame = readFrame()
                        if (frame == null) progress = "文件过大或无法读取，请重新选择课表文件。" else receiveFrame(frame, collector)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        progress = "无法读取课表，请检查文件或访问权限。"
                    } finally {
                        receiving = false
                    }
                }
            }
            val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
                result.contents?.let { frame ->
                    if (frame.startsWith("NPB1|")) {
                        bluetoothInvite = parseBluetoothInvite(frame)
                        progress = if (bluetoothInvite == null) "蓝牙配对码无效或已过期，请对方重新生成。" else ""
                    } else receive { frame }
                }
            }
            val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) receive {
                    withContext(Dispatchers.IO) {
                        contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use(::readTimetableShareFrame)
                    }
                }
            }
            fun scan() {
                val options = ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    .setPrompt("扫描对方的课表二维码或蓝牙配对码").setBeepEnabled(false)
                scanner.launch(options)
            }
            BackHandler(enabled = screen != "home") { screen = "home" }
            PocketTheme(preferences.themeAccent, preferences.themeMode) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { if (screen == "home") finish() else screen = "home" }) {
                                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回")
                            }
                            Text(if (screen == "view") receivedName.ifBlank { "收到的课表" } else "面对面分享课表",
                                modifier = Modifier.weight(1f), fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        AnimatedContent(targetState = screen,
                            transitionSpec = { fadeIn(tween(170)) togetherWith fadeOut(tween(100)) }, label = "课表分享页面切换") { displayedScreen ->
                        when (displayedScreen) {
                            "view" -> received?.let { schedule ->
                                TimetableScreen(schedule.courses, schedule.periods, schedule.semester,
                                    LocalDate.now(ZoneId.of("Asia/Shanghai")), false, preferences, {}, true,
                                    suspendedDates = schedule.suspendedDates, settingsOpensDisplay = true)
                            }
                            "show" -> {
                                val frame = frames[page]
                                var image by remember(frame) { mutableStateOf<Bitmap?>(null) }
                                LaunchedEffect(frame) {
                                    image = withContext(Dispatchers.Default) {
                                        try { qrBitmap(frame) } catch (_: Exception) { null }
                                    }
                                    if (image == null) {
                                        shareMessage = "无法生成二维码，请通过文件分享。"
                                        screen = "home"
                                    }
                                }
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    Text("请让对方在 NUIST Pocket 中扫码", fontWeight = FontWeight.Medium)
                                    Text("课表包含课程、地点、教师和上课时间，请只分享给你信任的人。")
                                    Text("二维码自生成起 30 分钟内有效；过期后返回并重新生成。", fontSize = 13.sp, style = tabularTextStyle())
                                    PocketCard(shape = PocketShapes.Hero) {
                                        Box(Modifier.fillMaxWidth().padding(12.dp).aspectRatio(1f), contentAlignment = Alignment.Center) {
                                            image?.let { Image(it.asImageBitmap(), "课表二维码", Modifier.fillMaxSize()) }
                                                ?: CircularProgressIndicator()
                                        }
                                    }
                                    Text("第 ${page + 1} 张，共 ${frames.size} 张", fontWeight = FontWeight.Medium, style = tabularTextStyle())
                                    if (frames.size > 1) Text("请按顺序扫描全部二维码。想只扫一次，可返回选择蓝牙发送。", fontSize = 13.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                        OutlinedButton(shape = PocketShapes.Control, enabled = page > 0, onClick = { page-- }) { Text("上一张") }
                                        Button(shape = PocketShapes.Control, enabled = page + 1 < frames.size, onClick = { page++ }) { Text("下一张") }
                                    }
                                }
                            }
                            else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text("分享与接收", fontSize = 27.sp, lineHeight = 37.sp, fontWeight = FontWeight.SemiBold)
                                Text("收到的课表独立保存，不影响你的课程和提醒。", fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                PocketCard(shape = PocketShapes.Hero) {
                                  Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("分享我的课表", fontWeight = FontWeight.Medium, fontSize = 17.sp)
                                    Text("课表较大时，可用蓝牙让对方只扫一次码。", fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Button(shape = PocketShapes.Control, enabled = own != null && !generating,
                                        onClick = { share(false) }, modifier = Modifier.fillMaxWidth()) { Text("生成我的课表二维码") }
                                    OutlinedButton(shape = PocketShapes.Control, enabled = own != null && !generating && !loading && !receiving,
                                        onClick = { bluetoothSend = true }, modifier = Modifier.fillMaxWidth()) { Text("通过蓝牙发送我的课表") }
                                    OutlinedButton(shape = PocketShapes.Control, enabled = own != null && !generating,
                                        onClick = { share(true) }, modifier = Modifier.fillMaxWidth()) { Text("通过系统分享课表文件") }
                                    Text(shareMessage.ifEmpty { if (loading) "正在读取课表…" else if (own == null) "请先同步或导入自己的课表。" else "二维码和文件在生成后 30 分钟内可导入。" }, fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = tabularTextStyle())
                                  }
                                }
                                PocketCard(shape = PocketShapes.Hero) {
                                  Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text("接收别人的课表", fontWeight = FontWeight.Medium, fontSize = 17.sp)
                                    Text("可扫描普通课表码或蓝牙配对码。扫到配对码后，确认接收才会连接对方。", fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    OutlinedButton(shape = PocketShapes.Control, enabled = !loading && !receiving, onClick = ::scan, modifier = Modifier.fillMaxWidth()) { Text("扫描对方的课表") }
                                    OutlinedButton(shape = PocketShapes.Control, enabled = !loading && !receiving, onClick = {
                                    filePicker.launch(arrayOf("*/*"))
                                }, modifier = Modifier.fillMaxWidth()) { Text("导入收到的课表文件") }
                                    if (progress.isNotEmpty()) Text(progress, fontSize = 13.sp, style = tabularTextStyle())
                                  }
                                }
                                val schedule = received
                                if (!receiving && (schedule != null || invalidSavedShare)) {
                                    PocketCard(shape = PocketShapes.Hero) {
                                      Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text("已接收", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                                        Text(receivedName.ifBlank { "收到的课表" }, fontWeight = FontWeight.Medium, fontSize = 17.sp)
                                        if (schedule != null) {
                                            Text(schedule.semester.code, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, style = tabularTextStyle())
                                            Button(shape = PocketShapes.Control, onClick = { screen = "view" }, modifier = Modifier.fillMaxWidth()) { Text("查看课表") }
                                        } else Text("这份课表无法读取，可以删除后重新接收。", fontSize = 13.sp)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            if (schedule != null) TextButton(onClick = { nameDraft = receivedName; editingName = true }) { Text("修改名称或备注") }
                                            TextButton(onClick = { confirmDelete = true }) { Text("删除") }
                                        }
                                        Text("再次接收会替换这份课表并重置备注。", fontSize = 12.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                      }
                                    }
                                }
                            }
                        }
                        }
                    }
                    if (!loading && (bluetoothSend || bluetoothInvite != null)) {
                        BluetoothShareDialog(
                            schedule = own,
                            invite = bluetoothInvite,
                            replacing = received != null || invalidSavedShare,
                            accept = { frame -> receiveFrame(frame, TimetableShareCollector()) },
                            onClose = { bluetoothSend = false; bluetoothInvite = null },
                        )
                    }
                    if (confirmDelete) AlertDialog(onDismissRequest = { confirmDelete = false },
                        title = { Text("删除收到的课表？") }, text = { Text("只删除这份收到的课表，不影响你自己的课程。") },
                        confirmButton = { TextButton(onClick = {
                            store.edit().remove("payload").remove("name").apply(); received = null; receivedName = ""; invalidSavedShare = false; progress = "已删除收到的课表"; confirmDelete = false
                        }) { Text("删除") } },
                        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } })
                    if (editingName) AlertDialog(onDismissRequest = { editingName = false },
                        title = { Text("课表名称或备注") }, text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(value = nameDraft, onValueChange = { nameDraft = it },
                                    shape = PocketShapes.Control, label = { Text("例如：小明的课表") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                Text("仅保存在本机；留空显示“收到的课表”。", fontSize = 12.sp)
                            }
                        }, confirmButton = { TextButton(onClick = {
                            receivedName = nameDraft.trim(); store.edit().putString("name", receivedName).apply(); editingName = false
                        }) { Text("保存") } }, dismissButton = { TextButton(onClick = { editingName = false }) { Text("取消") } })
                }
            }
        }
    }
}
