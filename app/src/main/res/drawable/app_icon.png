package com.sidra.fox

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.sidra.fox.ui.SidraApp
import com.sidra.fox.ui.SidraViewModel
import com.sidra.fox.ui.theme.SidraTheme

class MainActivity : ComponentActivity() {
    private val viewModel: SidraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val state by viewModel.state.collectAsState()
            SidraTheme(themeName = state.settings.theme) {
                SidraApp(viewModel)
            }
        }
    }
}