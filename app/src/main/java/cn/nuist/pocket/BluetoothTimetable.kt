package cn.nuist.pocket

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import java.io.Closeable
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class BluetoothConnectionException(message: String) : IOException(message)

// The UI requests permissions before launch. transfer() rechecks them and handles revocation.
@SuppressLint("MissingPermission")
internal suspend fun sendBluetoothTimetable(
    context: Context, invite: BluetoothInvite, frame: String,
    onStatus: (String) -> Unit, onListening: () -> Unit,
) = transfer(context, invite, sending = true) { adapter ->
    val listener = adapter.listenUsingRfcommWithServiceRecord("NUIST Pocket", invite.service)
    listener.whileOpen {
        withContext(Dispatchers.Main.immediate) {
            onListening()
            onStatus("等待对方扫码连接，请留意系统配对提示。")
        }
        val socket = listener.accept()
        socket.whileOpen {
            listener.close() // Only one peer may use this invitation.
            withContext(Dispatchers.Main.immediate) { onStatus("已连接，正在发送课表…") }
            writeBluetoothFrame(socket.inputStream, socket.outputStream, invite, frame)
        }
    }
}

@SuppressLint("MissingPermission")
internal suspend fun receiveBluetoothTimetable(
    context: Context, invite: BluetoothInvite, onStatus: (String) -> Unit,
): String = transfer(context, invite, sending = false) { adapter ->
    withContext(Dispatchers.Main.immediate) { onStatus("正在查找已配对设备…") }
    val device = matchingDevice(adapter.bondedDevices, invite.name) ?: run {
        withContext(Dispatchers.Main.immediate) { onStatus("正在搜索附近设备，请保持发送端可被发现…") }
        val nearby = discoverDevices(context.applicationContext, adapter)
        matchingDevice(nearby, invite.name)
            ?: throw BluetoothConnectionException("未找到发送设备，请确认两台手机在附近、发送端可被发现，再重新扫码。")
    }
    if (adapter.isDiscovering) adapter.cancelDiscovery()
    withContext(Dispatchers.Main.immediate) { onStatus("正在连接，请在两台手机上核对并确认系统配对提示。") }
    if (device.name != invite.name) throw BluetoothConnectionException("设备名称已更改，请重新扫码。")
    val socket = device.createRfcommSocketToServiceRecord(invite.service)
    socket.whileOpen {
        socket.connect()
        withContext(Dispatchers.Main.immediate) { onStatus("已连接，正在接收课表…") }
        readBluetoothFrame(socket.inputStream, socket.outputStream, invite)
    }
}

@SuppressLint("MissingPermission")
private fun matchingDevice(devices: Set<BluetoothDevice>, name: String): BluetoothDevice? {
    if (name.isBlank()) throw BluetoothConnectionException("缺少发送设备名称，请重新扫码。")
    // Resolve the adapter's device names after discovery. Never trust a broadcast's EXTRA_NAME.
    val matches = devices.filter { it.name == name }
    if (matches.size > 1) throw BluetoothConnectionException("有多台同名蓝牙设备，请修改发送端的蓝牙名称后重新分享。")
    return matches.singleOrNull()
}

@SuppressLint("MissingPermission")
private suspend fun discoverDevices(context: Context, adapter: BluetoothAdapter): Set<BluetoothDevice> =
    withContext(Dispatchers.Main.immediate) {
        val devices = mutableSetOf<BluetoothDevice>()
        val finished = CompletableDeferred<Unit>()
        var started = false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    BluetoothAdapter.ACTION_DISCOVERY_STARTED -> started = true
                    BluetoothDevice.ACTION_FOUND -> if (started) {
                        IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                            ?.let { devices.add(it) }
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (started) finished.complete(Unit)
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        if (adapter.isDiscovering) adapter.cancelDiscovery()
        // Bluetooth broadcasts originate from a privileged process outside the system UID.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        var requested = false
        try {
            requested = adapter.startDiscovery()
            if (!requested) throw BluetoothConnectionException("无法搜索设备，请检查蓝牙和附近设备权限。Android 11 还需要开启定位。")
            withTimeoutOrNull(30_000L) { finished.await() }
                ?: throw BluetoothConnectionException("搜索蓝牙设备超时，请重新扫码。")
            devices.toSet()
        } finally {
            context.unregisterReceiver(receiver)
            if (requested && !finished.isCompleted) {
                try { adapter.cancelDiscovery() } catch (_: SecurityException) { /* Permission revoked. */ }
            }
        }
    }

// accept(), connect() and stream I/O are blocking and ignore thread interruption.
// A sibling on IO closes the handle even while the worker is inside a system call.
private suspend fun <T> Closeable.whileOpen(block: suspend () -> T): T = coroutineScope {
    val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            try { this@whileOpen.close() } catch (_: IOException) { /* Already disconnected. */ }
        }
    }
    try {
        ensureActive()
        block()
    } finally {
        closer.cancel()
    }
}

@SuppressLint("MissingPermission")
private suspend fun <T : Any> transfer(
    context: Context, invite: BluetoothInvite, sending: Boolean, block: suspend (BluetoothAdapter) -> T,
): T {
    val now = System.currentTimeMillis()
    if (invite.expiresAt <= now) throw BluetoothConnectionException("蓝牙分享已过期，请重新生成二维码。")
    val remaining = if (sending) (invite.expiresAt - now).coerceAtMost(120_000L) else invite.expiresAt - now
    return withTimeoutOrNull(remaining) {
        withContext(Dispatchers.IO) {
            try {
                fun permitted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
                if (Build.VERSION.SDK_INT >= 31) {
                    if (!permitted(Manifest.permission.BLUETOOTH_CONNECT) ||
                        (!sending && !permitted(Manifest.permission.BLUETOOTH_SCAN))) throw SecurityException()
                } else if (!sending && !permitted(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    throw BluetoothConnectionException("请允许定位权限以查找附近的蓝牙设备。")
                }
                val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                    ?: throw BluetoothConnectionException("此设备不支持蓝牙。")
                if (!adapter.isEnabled) throw BluetoothConnectionException("请先开启蓝牙。")
                block(adapter)
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                if (failure is BluetoothFrameException || failure is BluetoothConnectionException) throw failure
                throw BluetoothConnectionException("蓝牙连接失败或已断开，请确认设备名称、配对提示和分享状态后重试。")
            } catch (_: SecurityException) {
                currentCoroutineContext().ensureActive()
                throw BluetoothConnectionException("无法使用蓝牙，请检查附近设备权限。Android 11 搜索设备还需要定位权限。")
            }
        }
    } ?: throw BluetoothConnectionException("蓝牙分享超时，请重新生成二维码。")
}
