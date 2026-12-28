// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.markdown

import android.content.Context
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.ratex.RaTeXFontLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * RaTeX 字体仓库。AAR 自带 KaTeX 字体资源（merged assets/fonts），
 * 这里负责一次性加载，并补登记 RaTeX 字重表里缺少的 Caligraphic-Bold 字形。
 */
internal object FormulaFontStore {
    private const val ASSET_DIR = "fonts"
    private const val BOLD_SCRIPT_ID = "Caligraphic-Bold"
    private const val BOLD_SCRIPT_FILE = "KaTeX_Caligraphic-Bold.ttf"

    private val initialized = AtomicBoolean(false)
    private val lock = Any()
    private val scriptFaces = ConcurrentHashMap<String, Typeface>()
    private var loadedState by mutableStateOf(false)

    @Composable
    fun rememberLoaded(): Boolean {
        val loaded = loadedState
        if (!loaded) {
            val appContext = LocalContext.current.applicationContext
            LaunchedEffect(appContext) {
                withContext(Dispatchers.IO) { load(appContext) }
            }
        }
        return loaded
    }

    fun load(context: Context) {
        if (initialized.get()) return
        synchronized(lock) {
            if (initialized.get()) return
            RaTeXFontLoader.ensureLoaded(context, ASSET_DIR)
            val boldScript = runCatching {
                Typeface.createFromAsset(context.assets, "$ASSET_DIR/$BOLD_SCRIPT_FILE")
            }.getOrNull()
            if (boldScript != null) scriptFaces[BOLD_SCRIPT_ID] = boldScript
            initialized.set(true)
            loadedState = true
        }
    }

    fun lookup(id: String): Typeface =
        RaTeXFontLoader.getTypeface(id) ?: scriptFaces[id] ?: Typeface.DEFAULT
}