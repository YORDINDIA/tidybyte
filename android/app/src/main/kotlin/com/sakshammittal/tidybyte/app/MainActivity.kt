package com.sakshammittal.tidybyte.app

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

// AppCompatActivity, not ComponentActivity: per-app language on API 30-32 needs it.
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent { TidyApp() }
    }
}

@Composable
fun TidyApp() {
    MaterialExpressiveTheme {
        Surface(Modifier.fillMaxSize()) {
            // Edge-to-edge: keep the text clear of the status bar and cutout.
            Text("TidyByte", Modifier.safeDrawingPadding())
        }
    }
}
