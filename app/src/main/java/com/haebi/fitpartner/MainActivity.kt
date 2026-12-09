package com.haebi.fitpartner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.haebi.fitpartner.ui.FitPartnerApp
import com.haebi.fitpartner.ui.theme.FitPartnerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FitPartnerTheme {
                FitPartnerApp()
            }
        }
    }
}
