package com.millibar.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.millibar.app.ui.screens.MillibarRootScreen
import com.millibar.app.ui.theme.MillibarTheme
import com.millibar.app.ui.viewmodel.MillibarViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as MillibarApp
        setContent {
            MillibarTheme {
                val vm: MillibarViewModel = viewModel(
                    factory = MillibarViewModel.factory(app.repository),
                )
                MillibarRootScreen(viewModel = vm)
            }
        }
    }
}
