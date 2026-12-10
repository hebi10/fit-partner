package com.haebi.fitpartner.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.OutlinedButton
import com.haebi.fitpartner.catalog.ExerciseCatalogScreen
import com.haebi.fitpartner.session.WorkoutPreviewEntry
import com.haebi.fitpartner.health.HealthPreviewEntry
import com.haebi.fitpartner.report.ReportPreviewEntry
import com.haebi.fitpartner.billing.ServicePreviewEntry
import com.haebi.fitpartner.photos.PrivatePhotoPreviewEntry
import com.haebi.fitpartner.runtime.RuntimeHome
import com.haebi.fitpartner.runtime.RuntimeTabContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.haebi.fitpartner.R
import com.haebi.fitpartner.navigation.AppTab
import com.haebi.fitpartner.navigation.ShellViewModel

private data class TabUi(val label: Int, val title: Int, val icon: Int, val summary: Int, val detail: Int)

private fun AppTab.ui(): TabUi = when (this) {
    AppTab.STATUS -> TabUi(R.string.tab_status, R.string.title_status, R.drawable.ic_status, R.string.status_summary, R.string.status_detail)
    AppTab.COMMUNITY -> TabUi(R.string.tab_community, R.string.title_community, R.drawable.ic_community, R.string.community_summary, R.string.community_detail)
    AppTab.WORKOUT -> TabUi(R.string.tab_workout, R.string.title_workout, R.drawable.ic_workout, R.string.workout_summary, R.string.workout_detail)
    AppTab.SERVICE -> TabUi(R.string.tab_service, R.string.title_service, R.drawable.ic_service, R.string.service_summary, R.string.service_detail)
    AppTab.SETTINGS -> TabUi(R.string.tab_settings, R.string.title_settings, R.drawable.ic_settings, R.string.settings_summary, R.string.settings_detail)
}

@Composable
fun FitPartnerApp(model: ShellViewModel = viewModel(),runtimeHome:RuntimeHome?=null,
    onEditProfile:()->Unit={},onRefreshAccount:()->Unit={},onLogout:()->Unit={},
    accountRefreshing:Boolean=false,accountError:Boolean=false) {
    val key by model.selectedKey.collectAsStateWithLifecycle()
    val selected = AppTab.fromKey(key)
    var showCatalog by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = !showCatalog && selected != AppTab.default) { model.backToDefault() }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                if(runtimeHome!=null) {
                    RuntimeTabContent(selected,runtimeHome,Modifier.widthIn(max=720.dp).fillMaxWidth(),
                        onEditProfile,onRefreshAccount,onLogout,accountRefreshing,accountError)
                } else if (showCatalog && selected == AppTab.WORKOUT) {
                    ExerciseCatalogScreen(onClose = { showCatalog = false }, modifier = Modifier.widthIn(max = 720.dp).fillMaxSize())
                } else {
                    FoundationScreen(selected, Modifier.widthIn(max = 720.dp).fillMaxWidth(), onOpenCatalog = if (selected == AppTab.WORKOUT) ({ showCatalog = true }) else null)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                FitPartnerNavigation(selected, { showCatalog = false; model.select(it) }, Modifier.widthIn(max = 720.dp).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun FoundationScreen(tab: AppTab, modifier: Modifier = Modifier, onOpenCatalog: (() -> Unit)? = null) {
    val ui = tab.ui()
    Column(
        modifier.testTag("screen_" + tab.key).verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            stringResource(ui.title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() },
        )
        HorizontalDivider()
        Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(ui.icon), contentDescription = null, modifier = Modifier.size(32.dp))
                Text(stringResource(R.string.foundation_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(ui.summary), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(stringResource(ui.detail), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (tab == AppTab.STATUS) { HealthPreviewEntry(); ReportPreviewEntry() }
        onOpenCatalog?.let { action ->
            OutlinedButton(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("open_catalog")) { Text("운동 종목 검색") }
        }
        if (tab == AppTab.WORKOUT) WorkoutPreviewEntry()
        if (tab == AppTab.SERVICE) ServicePreviewEntry()
        if (tab == AppTab.COMMUNITY) PrivatePhotoPreviewEntry()
        Text(stringResource(R.string.foundation_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.foundation_version), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FitPartnerNavigation(selected: AppTab, onSelect: (AppTab) -> Unit, modifier: Modifier) {
    Row(
        modifier.selectableGroup().padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AppTab.entries.forEach { tab ->
            val ui = tab.ui()
            val active = selected == tab
            val ink = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier.weight(1f).heightIn(min = 64.dp)
                    .selectable(selected = active, role = Role.Tab, onClick = { onSelect(tab) })
                    .testTag("tab_" + tab.key).padding(horizontal = 2.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box(
                    Modifier.size(width = 48.dp, height = 28.dp)
                        .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(ui.icon), contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
                }
                Text(
                    stringResource(ui.label),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelSmall,
                    color = ink,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                )
            }
        }
    }
}
