package com.github.tor1ant.govnach

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import com.github.tor1ant.govnach.di.appModule
import com.github.tor1ant.govnach.ui.navigation.AppNavigator
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.error.KoinApplicationAlreadyStartedException

class MainActivity : ComponentActivity() {

    /**
     * Разрешение на уведомления (Android 13+). Спрашиваем один раз при запуске:
     * без него ответы в тредах видны только внутри приложения.
     */
    private val requestNotifications = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Отказ не мешает приложению: счётчики в панели трекера работают всегда. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            startKoin {
                androidContext(this@MainActivity.applicationContext)
                modules(appModule)
            }
        } catch (e: KoinApplicationAlreadyStartedException) {
            // Process-wide Koin уже собран — переинициализация не нужна.
        }

        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        askForNotificationPermission()

        // Back stack живёт здесь, чтобы системный «назад» возвращал с доски/треда, а не закрывал приложение.
        val navigator = AppNavigator()

        setContent {
            BackHandler(enabled = navigator.canGoBack) { navigator.back() }
            App(navigator = navigator)
        }
    }

    private fun askForNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Preview
@Composable
fun AppAndroidPreview() {
    App()
}
