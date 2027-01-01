package com.androidjarvis.assistant.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.androidjarvis.assistant.tools.TermuxCommandRunner
import com.androidjarvis.assistant.ui.theme.JarvisTypography
import com.androidjarvis.assistant.ui.theme.LocalJarvisPalette

@Composable
fun TermuxSetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val palette = LocalJarvisPalette.current
    var installed by remember(context) { mutableStateOf(TermuxCommandRunner.isTermuxInstalled(context)) }
    var hasPermission by remember(context) {
        mutableStateOf(ContextCompat.checkSelfPermission(context, "com.termux.permission.RUN_COMMAND") == PackageManager.PERMISSION_GRANTED)
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                installed = TermuxCommandRunner.isTermuxInstalled(context)
                hasPermission = ContextCompat.checkSelfPermission(
                    context,
                    "com.termux.permission.RUN_COMMAND"
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(palette.background)
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Top
    ) {
        SettingsTopBar(title = "Termux shell", backLabel = "back", onBack = onBack)
        Spacer(Modifier.height(18.dp))
        Text(
            if (installed) "Termux detected." else "Termux is not installed.",
            style = JarvisTypography.bodyLight,
            color = palette.primary
        )
        Text(
            if (hasPermission) "Run-command permission: granted." else "Run-command permission: needs approval in Android settings.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(18.dp))
        Text(
            "Setup steps:\n" +
                "1. Install Termux 0.109 or newer from F-Droid or GitHub. Keep Termux add-ons from the same source.\n" +
                "2. Open Termux and allow its first setup to finish.\n" +
                "3. In Termux, enable external commands in ~/.termux/termux.properties: allow-external-apps=true, then restart Termux.\n" +
                "4. In Android Settings → Apps → ForgeAI → Permissions → Additional permissions, allow ‘Run commands in Termux environment’.\n" +
                "5. Ask Forge to run a command. Forge will show the exact command and working directory for approval first.",
            style = JarvisTypography.bodyLight,
            color = palette.secondary
        )
        Spacer(Modifier.height(16.dp))
        TextButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                runCatching {
                    context.startActivity(context.packageManager.getLaunchIntentForPackage("com.termux"))
                }
            },
            enabled = installed
        ) {
            Text("open Termux", color = palette.primary)
        }
        TextButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            }
        ) {
            Text("open ForgeAI app permissions", color = palette.primary)
        }
    }
}
