package io.github.lturcsanyi.gtodo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun PermissionScreen(denied: Boolean, onRequest: () -> Unit, onOpenAppSettings: () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
    ) {
        Text("gtodo", style = MaterialTheme.typography.headlineMedium)
        Text(
            "gtodo reads and edits the calendars already synced to this phone. " +
                "No sign-in needed.",
            textAlign = TextAlign.Center,
        )
        Button(onClick = onRequest) { Text("Allow calendar access") }
        // After "Don't allow" twice, Android stops showing the prompt.
        if (denied) {
            OutlinedButton(onClick = onOpenAppSettings) { Text("Open app settings") }
        }
    }
}
