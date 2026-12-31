package com.mangalume.reader

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mangalume.reader.ui.AppRoot
import com.mangalume.reader.ui.theme.MangaLumeTheme
import com.mangalume.reader.update.ChapterNotifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull

class MainActivity : ComponentActivity() {
    /**
     * v0.9.0: pending new-chapter notification tap. Set on cold start (onCreate with savedInstanceState == null)
     * and on every warm `onNewIntent`; collected once inside Compose and handed to [AppViewModel.handleNotificationIntent].
     */
    private val notificationIntent = MutableStateFlow<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        // Cold start from a notification tap. Skipped on configuration-change / process-death recreation so
        // the same launch intent is never re-applied after the user already navigated elsewhere.
        if (savedInstanceState == null) {
            val launchIntent: Intent? = intent
            if (launchIntent != null &&
                (launchIntent.hasExtra(ChapterNotifier.EXTRA_OPEN_TAB) ||
                    launchIntent.hasExtra(ChapterNotifier.EXTRA_TITLE_KEY))
            ) {
                notificationIntent.value = launchIntent
            }
        }
        val app = application as MangaLumeApplication
        setContent {
            val vm = viewModel<AppViewModel>(
                factory = viewModelFactory {
                    initializer<AppViewModel> { AppViewModel(app) }
                }
            )
            LaunchedEffect(Unit) {
                notificationIntent.filterNotNull().collect { pending ->
                    // Clear before handling so a failure can never replay the same navigation forever; only
                    // clear our own value so a newer intent arriving in the meantime is never dropped.
                    if (notificationIntent.value === pending) notificationIntent.value = null
                    vm.handleNotificationIntent(pending)
                }
            }
            val amoled by vm.amoled.collectAsStateWithLifecycle()
            MangaLumeTheme(amoled = amoled) {
                AppRoot(vm = vm, activity = this)
            }
        }
    }

    /** Warm notification tap while the activity is already alive (PendingIntent flags SINGLE_TOP | CLEAR_TOP). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        notificationIntent.value = intent
    }
}
