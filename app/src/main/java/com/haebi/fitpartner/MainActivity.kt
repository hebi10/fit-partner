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
import com.haebi.fitpartner.onboarding.EncryptedOfflineSessionCache
import com.haebi.fitpartner.onboarding.OnboardingViewModel
import com.haebi.fitpartner.onboarding.PlatformAuth
import com.haebi.fitpartner.runtime.PlatformRuntime
import com.haebi.fitpartner.billing.PlatformBilling
import com.haebi.fitpartner.runtime.RuntimeHome
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
                OnboardingViewModel(gateway,PlatformRuntime.profiles(gateway),
                    if(gateway.production&&gateway.available)EncryptedOfflineSessionCache(applicationContext,gateway::currentUid)else null) as T
        }
        setContent {
            FitPartnerTheme {
                val model: OnboardingViewModel = viewModel(factory=factory)
                var preview by rememberSaveable { mutableStateOf(false) }
                val state by model.state.collectAsStateWithLifecycle()
                val planClient=remember(gateway){PlatformRuntime.plans(gateway)}
                val nutritionClient=remember(gateway){PlatformRuntime.nutrition(gateway)}
                val billing=remember(gateway){PlatformBilling.create(applicationContext,gateway)}
                val photos=remember(gateway){PlatformRuntime.photos(gateway)}
                val community=remember(gateway){PlatformRuntime.community(gateway)}
                val sync=remember(gateway){PlatformRuntime.recordSync(gateway)}
                val account=state.runtimeAccount
                if (state.runtimeHome && account!=null) {
                    FitPartnerApp(runtimeHome=RuntimeHome(state.draft,account,model.recordAccess(),planClient.takeUnless{state.offline},nutritionClient.takeUnless{state.offline},billing.takeUnless{state.offline},photos.takeUnless{state.offline},community.takeUnless{state.offline},state.offline,sync.takeUnless{state.offline}),onEditProfile=model::editProfile,
                        onRefreshAccount=model::refreshAccount,onLogout=model::signOut,accountRefreshing=state.saving,accountError=state.serverError)
                } else if (BuildConfig.DEBUG && preview) {
                    FitPartnerApp()
                } else {
                    OnboardingScreen(model, onPreview=if(BuildConfig.DEBUG) ({ preview=true }) else null)
                }
            }
        }
    }
}
