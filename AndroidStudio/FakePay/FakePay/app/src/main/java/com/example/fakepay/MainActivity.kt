package com.example.fakepay

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.example.fakepay.ui.PayApp
import com.example.fakepay.ui.FakePayTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            FakePayTheme {
                PayApp()
            }
        }
    }
}
