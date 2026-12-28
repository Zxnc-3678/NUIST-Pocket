package cn.nuist.pocket

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cn.nuist.pocket.data.*
import kotlinx.coroutines.CancellationException

@Composable
internal fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(attempt) { mutableStateOf<Result<ReleaseCheck>?>(null) }
    LaunchedEffect(attempt) {
        result = try {
            Result.success(checkRelease(BuildConfig.VERSION_NAME))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Result.failure(error)
        }
    }
    val release = result?.getOrNull()
    val loading = result == null
    val title = when {
        loading -> "正在检查更新"
        release == null -> "暂时无法检查更新"
        release.newer -> "发现新版本 ${release.tag}"
        else -> "暂无新版本"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("当前版本 v${BuildConfig.VERSION_NAME}")
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    release == null -> Text("未能获取 GitHub 正式版信息，请稍后重试或直接查看发布页。")
                    release.newer -> Text("请在 GitHub 发布页下载 APK，安装前可查看更新说明。")
                    else -> Text("GitHub 最新正式版 ${release.tag}")
                }
            }
        },
        confirmButton = {
            when {
                loading -> TextButton(onClick = onDismiss) { Text("取消") }
                release == null -> TextButton(onClick = { attempt++ }) { Text("重试") }
                release.newer -> TextButton(onClick = {
                    openRelease(context, "$RELEASES_URL/tag/${release.tag}")
                }) { Text("查看更新") }
                else -> TextButton(onClick = onDismiss) { Text("知道了") }
            }
        },
        dismissButton = {
            if (!loading && release?.newer != true) TextButton(onClick = { openRelease(context, RELEASES_URL) }) { Text("发布页") }
            if (release?.newer == true) TextButton(onClick = onDismiss) { Text("稍后") }
        },
    )
}

private fun openRelease(context: android.content.Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (_: android.content.ActivityNotFoundException) {
        Toast.makeText(context, "未找到可打开 GitHub 的浏览器", Toast.LENGTH_SHORT).show()
    }
}
