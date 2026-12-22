package cn.nuist.pocket

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import cn.nuist.pocket.data.WallpaperLibrary
import cn.nuist.pocket.data.WallpaperLibraryState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class WallpaperSession(context: Context, private val scope: CoroutineScope) {
    val store = WallpaperLibrary(context)
    var library by mutableStateOf<WallpaperLibraryState?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    private data class Frame(val path: String, val bitmap: Bitmap)
    private var frame by mutableStateOf<Frame?>(null)

    val bitmap: Bitmap?
        get() = frame?.takeIf { it.path in library?.paths.orEmpty() }?.bitmap

    fun change(operation: WallpaperLibrary.() -> WallpaperLibraryState) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val next = withContext(Dispatchers.IO) { store.operation() }
                library = next
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = if (failure is IllegalArgumentException) failure.message else "壁纸操作未完成，请重试。"
            } finally {
                busy = false
            }
        }
    }

    suspend fun display(path: String?) {
        if (path == null) {
            frame = null
            return
        }
        val original = frame?.takeIf { it.path == path }?.bitmap
            ?: withContext(Dispatchers.IO) { store.load(path)?.apply { prepareToDraw() } } ?: return
        if (library?.activeWallpaperPath != path) return
        frame = Frame(path, original)
    }
}

@Composable
internal fun rememberWallpaperSession(): WallpaperSession {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember(context, scope) { WallpaperSession(context, scope) }
    val path = session.library?.activeWallpaperPath
    LaunchedEffect(session) { session.change { initializeForLaunch() } }
    LaunchedEffect(session, path) { session.display(path) }
    return session
}
