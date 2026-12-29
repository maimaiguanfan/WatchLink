package io.github.watchlink

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.watchlink.ui.WatchLinkPage

/**
 * Hosts WatchLink sub-pages in a dedicated Activity so Android / ColorOS natively drives
 * TYPE_CROSS_ACTIVITY predictive back previews back to the previous page.
 */
class SubPageActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_PAGE = "watchlink_page"

        internal fun intent(context: Context, page: WatchLinkPage): Intent =
            Intent(context, SubPageActivity::class.java).putExtra(EXTRA_PAGE, page.name)
    }

    private lateinit var page: WatchLinkPage

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WatchLinkController.attach(applicationContext)
        val parsed = intent.getStringExtra(EXTRA_PAGE)?.let { name ->
            runCatching { WatchLinkPage.valueOf(name) }.getOrNull()
        }
        if (parsed == null || parsed == WatchLinkPage.HOME) {
            finish()
            return
        }
        page = parsed
        setContent {
            WatchLinkHostScreen(
                activity = this,
                page = page,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        WatchLinkController.onActivityResumed()
        if (::page.isInitialized && page == WatchLinkPage.LIVE_SOURCES) WatchLinkController.openLiveSources()
    }

    override fun onPause() {
        if (::page.isInitialized && page == WatchLinkPage.LIVE_SOURCES) WatchLinkController.closeLiveSources()
        WatchLinkController.onActivityPaused()
        super.onPause()
    }

}
