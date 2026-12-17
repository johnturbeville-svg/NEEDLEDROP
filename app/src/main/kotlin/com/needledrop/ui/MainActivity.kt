package com.needledrop.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        System.loadLibrary("needledrop")
        setContent { MaterialTheme { Text("Needledrop ${coreVersion()}") } }
    }

    companion object {
        @JvmStatic external fun coreVersion(): String
    }
}
