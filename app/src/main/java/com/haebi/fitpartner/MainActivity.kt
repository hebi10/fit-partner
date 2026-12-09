package com.haebi.fitpartner

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.haebi.fitpartner.onboarding.OnboardingScreen
import com.haebi.fitpartner.onboarding.OnboardingViewModel
import com.haebi.fitpartner.onboarding.PlatformAuth
import com.haebi.fitpartner.ui.FitPartnerApp
import com.haebi.fitpartner.ui.theme.FitPartnerTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val gateway = PlatformAuth.create(applicationContext)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                OnboardingViewModel(gateway) as T
        }
        setContent {
            FitPartnerTheme {
                val model: OnboardingViewModel = viewModel(factory=factory)
                var preview by rememberSaveable { mutableStateOf(false) }
                if (BuildConfig.DEBUG && preview) {
                    FitPartnerApp()
                } else {
                    OnboardingScreen(model, onPreview=if(BuildConfig.DEBUG) ({ preview=true }) else null)
                }
            }
        }
    }
}
