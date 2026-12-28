package com.mangalume.reader

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.mangalume.reader.ui.AppRoot
import com.mangalume.reader.ui.theme.MangaLumeTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val app = application as MangaLumeApplication
        setContent {
            val vm = viewModel<AppViewModel>(
                factory = viewModelFactory {
                    initializer<AppViewModel> { AppViewModel(app) }
                }
            )
            val amoled by vm.amoled.collectAsStateWithLifecycle()
            MangaLumeTheme(amoled = amoled) {
                AppRoot(vm = vm, activity = this)
            }
        }
    }
}
