package io.github.offlineglass.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.github.offlineglass.config.ManagerSettings
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun ManagerRoot(settings: ManagerSettings, actions: UiActions) {
    WarmAppIcons(settings.installedPackages)
    var selectedPageName by rememberSaveable { mutableStateOf(ManagerPage.HOME.name) }
    val selectedPage = ManagerPage.available.firstOrNull { it.name == selectedPageName } ?: ManagerPage.HOME
    val onSelected: (ManagerPage) -> Unit = { selectedPageName = it.name }

    val dark = isSystemInDarkTheme()
    val sliderGestures = remember { ManagerSliderGesture() }

    CompositionLocalProvider(
        LocalManagerSliderGesture provides sliderGestures,
        LocalManagerControlPrimary provides MiuixTheme.colorScheme.primary,
        LocalManagerLanguage provides settings.language,
        LocalIosStyle provides settings.iosStyle,
        LocalIosAccentColor provides null,
        LocalIosDark provides dark,
        LocalIosSmoothing provides settings.glass.cornerSmoothing,
    ) {
        val rootBackdrop = rememberLayerBackdrop()
        val alertScene = rememberManagerGlasmioScene(Color.Transparent)
        var alertMounted by remember { mutableStateOf(false) }
        var popupMenu by remember { mutableStateOf<ManagerPopupMenu?>(null) }
        var confirmation by remember { mutableStateOf<ManagerConfirmation?>(null) }
        val notice = rememberRootPermissionNotice()
        val alert = confirmation?.let { request ->
            ManagerAlert(
                request.title,
                request.body,
                onDismiss = { if (confirmation === request) confirmation = null },
                onConfirm = {
                    if (confirmation === request) {
                        confirmation = null
                        request.confirm()
                    }
                },
            )
        } ?: notice.takeIf { popupMenu == null }

        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .then(if (alert != null || alertMounted) Modifier.managerGlasmioSource(alertScene) else Modifier)
                    .then(if (popupMenu != null && !settings.solidBarEnabled) Modifier.layerBackdrop(rootBackdrop) else Modifier),
            ) {
                CompositionLocalProvider(
                    LocalOpenManagerPopupMenu provides { popupMenu = it },
                    LocalManagerConfirmation provides { confirmation = it },
                ) {
                    MiuixManager(settings, selectedPage, onSelected, actions)
                }
            }
            popupMenu?.let { menu ->
                ManagerGlassPopupMenu(settings, rootBackdrop, menu, dark, onDismiss = { popupMenu = null })
            }
            ManagerGlassDialog(alertScene, alert) { alertMounted = it }
        }
    }
}
