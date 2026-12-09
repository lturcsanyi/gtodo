package io.github.lturcsanyi.gtodo

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.lturcsanyi.gtodo.ui.GtodoTheme
import io.github.lturcsanyi.gtodo.ui.PermissionScreen
import io.github.lturcsanyi.gtodo.ui.SettingsScreen
import io.github.lturcsanyi.gtodo.ui.TodoScreen
import io.github.lturcsanyi.gtodo.ui.TodoViewModel

private val CALENDAR_PERMISSIONS = arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)

fun hasCalendarPermission(context: Context): Boolean = CALENDAR_PERMISSIONS.all {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            GtodoTheme {
                AppRoot()
            }
        }
    }
}

@Composable
private fun AppRoot(vm: TodoViewModel = viewModel()) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasCalendarPermission(context)) }
    var denied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasCalendarPermission(context)
        denied = !granted
    }
    // Re-check when coming back from the system app settings page.
    LifecycleResumeEffect(Unit) {
        granted = hasCalendarPermission(context)
        onPauseOrDispose { }
    }

    if (!granted) {
        PermissionScreen(
            denied = denied,
            onRequest = { launcher.launch(CALENDAR_PERMISSIONS) },
            onOpenAppSettings = {
                context.startActivity(
                    Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                )
            },
        )
        return
    }

    LaunchedEffect(Unit) { vm.start() }
    val state by vm.state.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }

    if (!state.settings.isComplete || showSettings) {
        val firstRun = !state.settings.isComplete
        BackHandler(enabled = !firstRun) { showSettings = false }
        SettingsScreen(
            calendars = state.calendars,
            initial = state.settings,
            onSave = {
                vm.saveSettings(it)
                showSettings = false
            },
            onClose = if (firstRun) null else ({ showSettings = false }),
        )
    } else {
        TodoScreen(vm, onOpenSettings = { showSettings = true })
    }
}
