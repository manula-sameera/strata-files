package dev.strata.files

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.strata.files.ui.StrataRoot
import dev.strata.files.ui.theme.StrataTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            StrataTheme {
                StrataRoot()
            }
        }
    }
}
