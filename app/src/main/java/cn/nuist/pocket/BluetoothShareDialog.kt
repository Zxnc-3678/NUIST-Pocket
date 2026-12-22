package cn.nuist.pocket

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import cn.nuist.pocket.data.WidgetSchedule
import cn.nuist.pocket.data.encodeSharedTimetable
import cn.nuist.pocket.data.timetableShareFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext

private enum class TransferStep { CONFIRM, AUTHORIZING, ACTIVE, COMPLETE, FAILED }

private fun bluetoothPermissions(sending: Boolean): Array<String> = when {
    Build.VERSION.SDK_INT >= 31 -> arrayOf(Manifest.permission.BLUETOOTH_CONNECT,
        if (sending) Manifest.permission.BLUETOOTH_ADVERTISE else Manifest.permission.BLUETOOTH_SCAN)
    sending -> emptyArray()
    else -> arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
}

// Android 12+ Bluetooth calls follow the role-specific permission check below.
@SuppressLint("MissingPermission")
@Composable
internal fun BluetoothShareDialog(
    schedule: WidgetSchedule?,
    invite: BluetoothInvite?,
    replacing: Boolean,
    accept: suspend (String) -> Boolean,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val sending = invite == null
    val permissions = remember(sending) { bluetoothPermissions(sending) }
    val adapter = remember { context.getSystemService(BluetoothManager::class.java)?.adapter }
    var step by remember { mutableStateOf(TransferStep.CONFIRM) }
    var status by remember { mutableStateOf("") }
    var code by remember { mutableStateOf<Bitmap?>(null) }
    var senderName by remember { mutableStateOf("") }
    fun fail(message: String) {
        step = TransferStep.FAILED
        status = message
        code = null
    }
    val systemRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (sending && result.resultCode <= 0) fail("未允许临时可发现，已停止发送。")
        else if (!sending && result.resultCode != Activity.RESULT_OK) fail("未开启蓝牙，已停止接收。")
        else step = TransferStep.ACTIVE
    }
    fun afterPermission() {
        try {
            when {
                permissions.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
                    fail("缺少蓝牙传输权限。可在系统设置中允许后重试。")
                adapter == null -> fail("这台设备不支持蓝牙传输。")
                sending -> systemRequest.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                    .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120))
                Build.VERSION.SDK_INT < 31 && context.getSystemService(LocationManager::class.java)?.isLocationEnabled != true ->
                    fail("请开启系统定位服务，再扫码查找附近设备。")
                !adapter.isEnabled -> systemRequest.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                else -> step = TransferStep.ACTIVE
            }
        } catch (_: Exception) {
            fail("无法打开系统蓝牙授权，请检查蓝牙设置。")
        }
    }
    val permissionRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterPermission()
    }
    fun begin() {
        if (invite != null && invite.expiresAt <= System.currentTimeMillis()) {
            fail("配对码已过期，请对方重新生成。")
            return
        }
        step = TransferStep.AUTHORIZING
        status = "等待系统授权…"
        if (permissions.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }) {
            try { permissionRequest.launch(permissions) }
            catch (_: Exception) { fail("无法申请权限，请检查系统设置。") }
        } else afterPermission()
    }

    // Removing the dialog cancels both the listener and the incoming connection attempt.
    LaunchedEffect(step) {
        if (step != TransferStep.ACTIVE) return@LaunchedEffect
        try {
            if (invite == null) {
                status = "正在准备课表…"
                val frame = withContext(Dispatchers.Default) { timetableShareFile(encodeSharedTimetable(requireNotNull(schedule))) }
                val name = withContext(Dispatchers.IO) { adapter?.name }
                if (name.isNullOrBlank()) {
                    fail("无法读取本机蓝牙名称，请先在系统设置中设置设备名称。")
                    return@LaunchedEffect
                }
                val outgoing = withContext(Dispatchers.Default) { newBluetoothInvite(name) }
                if (parseBluetoothInvite(outgoing.encode()) == null) {
                    fail("本机蓝牙名称不适用于配对码，请修改名称后重试。")
                    return@LaunchedEffect
                }
                senderName = name
                val bitmap = withContext(Dispatchers.Default) { qrBitmap(outgoing.encode()) }
                sendBluetoothTimetable(context, outgoing, frame, onStatus = { status = it }, onListening = { code = bitmap })
                code = null
                status = "课表已发出，请在对方设备上确认是否保存成功。"
            } else {
                status = "正在查找对方设备…"
                val frame = receiveBluetoothTimetable(context, invite) { status = it }
                status = "正在验证课表…"
                if (!accept(frame)) {
                    fail("课表已过期或内容不完整，原有课表已保留。")
                    return@LaunchedEffect
                }
                status = "课表已保存到本机，可在“已接收”中查看。"
            }
            step = TransferStep.COMPLETE
        } catch (_: TimeoutCancellationException) {
            fail("蓝牙传输超时，请重新生成配对码。")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val reason = when (error) {
                is BluetoothConnectionException, is BluetoothFrameException -> error.message
                else -> null
            }
            fail(reason ?: "蓝牙传输失败，请检查设备距离和蓝牙权限。")
        }
    }
    val finished = step == TransferStep.COMPLETE || step == TransferStep.FAILED
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (sending) "蓝牙发送课表" else "蓝牙接收课表") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (step) {
                    TransferStep.CONFIRM -> {
                        if (sending) {
                            Text("系统将请求让附近设备在 120 秒内发现本机。取消发送后，系统仍可能在剩余时间内保持可发现。")
                            Text("课表含课程、地点、教师和上课时间。请只让你信任的人扫描配对码。")
                        } else {
                            Text("连接附近的“${invite?.name}”并接收课表？请先与对方核对设备名。")
                            if (Build.VERSION.SDK_INT < 31) Text("此系统需要定位权限和定位服务才能搜索蓝牙设备。")
                            if (replacing) Text("接收成功后会替换之前收到的课表，并清除它的备注。")
                        }
                        Text("请保持两台设备靠近。如系统弹出配对请求，请核对双方显示的信息后再确认。")
                    }
                    TransferStep.ACTIVE, TransferStep.AUTHORIZING -> {
                        val view = LocalView.current
                        DisposableEffect(view) {
                            val previous = view.keepScreenOn
                            view.keepScreenOn = true
                            onDispose { view.keepScreenOn = previous }
                        }
                        Text(status)
                        code?.let {
                            Image(it.asImageBitmap(), "蓝牙配对码", Modifier.fillMaxWidth().aspectRatio(1f))
                            Text("本机名称为“$senderName”。请对方在 2 分钟内点“扫描对方的课表”，扫码并确认接收。")
                        } ?: CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    }
                    TransferStep.COMPLETE -> Text(status)
                    TransferStep.FAILED -> {
                        Text(status)
                        Text("也可以使用普通课表二维码或课表文件。")
                    }
                }
            }
        },
        confirmButton = {
            if (step == TransferStep.CONFIRM) {
                TextButton(onClick = ::begin) { Text(if (sending) "继续发送" else "连接并接收") }
            } else if (finished) TextButton(onClick = onClose) { Text("关闭") }
        },
        dismissButton = {
            if (!finished) TextButton(onClick = onClose) { Text("取消") }
        },
    )
}
