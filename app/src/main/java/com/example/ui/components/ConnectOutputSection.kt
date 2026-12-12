package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.mediarouter.media.MediaRouter
import com.example.playback.WavTapeConnect

@Composable
internal fun ConnectOutputSection() {
    val context = LocalContext.current
    val sdk by WavTapeConnect.sdk.collectAsState()
    val state by WavTapeConnect.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    var authorize by remember { mutableStateOf<MediaRouter.RouteInfo?>(null) }
    authorize?.let { route ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { authorize = null },
            title = { Text("Send local audio to ${route.name}?") },
            text = { Text("This Cast receiver can receive local files and offline downloads over unencrypted Wi-Fi or Ethernet for this session. Choose a receiver you trust on a private network.") },
            confirmButton = { TextButton(onClick = {
                WavTapeConnect.allowLocalMedia(com.google.android.gms.cast.CastDevice.getFromBundle(route.extras)?.deviceId)
                authorize = null
                route.select()
            }) { Text("Allow local audio") } },
            dismissButton = { TextButton(onClick = {
                WavTapeConnect.allowLocalMedia(null)
                authorize = null
                route.select()
            }) { Text("Public audio only") } }
        )
    }
    var routes by remember { mutableStateOf<List<MediaRouter.RouteInfo>>(emptyList()) }
    DisposableEffect(sdk, open) {
        val selector = sdk?.mergedSelector
        if (!open || selector == null) onDispose { }
        else {
            val router = MediaRouter.getInstance(context)
            fun update() {
                routes = router.routes.filter { it.isEnabled && !it.isDefault && it.matchesSelector(selector) }
            }
            val observation = object : MediaRouter.Callback() {
                override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
                override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
                override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = update()
            }
            router.addCallback(selector, observation, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            update()
            onDispose { router.removeCallback(observation) }
        }
    }

    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text("WavTape Connect", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(listOfNotNull(state.device, state.status).joinToString(" • "), color = Color.White.copy(alpha = .72f), fontSize = 11.sp)
            }
            if (state.active || state.transferring) {
                TextButton(onClick = WavTapeConnect::disconnect) { Text("Disconnect", color = Color.White) }
            } else TextButton(onClick = {
                open = !open
                if (open) WavTapeConnect.discover(context)
            }) { Text(if (open) "Hide" else "Find devices", color = Color.White) }
        }
        if (open && !state.active && !state.transferring && sdk != null) {
            Column(Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState())) {
                if (routes.isEmpty()) Text("Searching for Cast devices…", color = Color.White.copy(alpha = .72f),
                    fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp))
                routes.forEach { route ->
                    val type = when (route.deviceType) {
                        MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER -> "Speaker"
                        MediaRouter.RouteInfo.DEVICE_TYPE_TV -> "TV"
                        else -> "Cast device"
                    }
                    TextButton(onClick = {
                        if (com.google.android.gms.cast.CastDevice.getFromBundle(route.extras) != null) authorize = route
                        else route.select()
                    }) { Text("${route.name} • $type", color = Color.White) }
                }
            }
        }
    }
}
