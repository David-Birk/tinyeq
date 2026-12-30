package com.tinyeq

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import com.tinyeq.ui.EqScreen
import com.tinyeq.ui.TinyEqTheme

class MainActivity : ComponentActivity() {
    private val vm: EqViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Die App ist immer dunkel, also immer helle Symbole in den Systemleisten.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            TinyEqTheme {
                EqScreen(vm)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.checkForUpdates()
    }
}
