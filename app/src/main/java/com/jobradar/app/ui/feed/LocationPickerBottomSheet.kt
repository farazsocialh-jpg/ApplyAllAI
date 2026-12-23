package com.jobradar.app.ui.feed

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.LocationManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.jobradar.app.data.DiscoveryClient
import com.jobradar.app.ui.theme.ApplyAllTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.coroutines.resume

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LocationPickerBottomSheet(
    selectedCode: String,
    includeGlobalRemote: Boolean,
    onDismiss: () -> Unit,
    onLocationSelected: (code: String, city: String, globalRemote: Boolean) -> Unit,
) {
    val p = ApplyAllTheme.palette
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var query by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var detecting by remember { mutableStateOf(false) }

    fun startDetection() {
        detectLocation(context, scope, { detecting = it }, { statusMessage = it }) { code, city ->
            onLocationSelected(code, city, false)
            onDismiss()
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) startDetection() else statusMessage = "Location permission denied. Pick a country below."
    }

    fun requestLocate() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) startDetection() else permissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    val filtered = remember(query) {
        val q = query.trim()
        val base = DiscoveryClient.COUNTRY_CATALOG
        if (q.isBlank()) base else base.filter {
            it.name.contains(q, ignoreCase = true) || it.code.contains(q, ignoreCase = true)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = if (p.isDark) Color(0xFF1C2128) else Color(0xFFFFFFFF),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Location", style = MaterialTheme.typography.titleLarge, color = p.primaryText)

            Button(
                onClick = { if (!detecting) requestLocate() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (detecting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.size(8.dp))
                    Text("Locating…")
                } else {
                    Icon(Icons.Filled.Place, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text("Locate me")
                }
            }

            statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = p.secondaryText)
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Search country...") },
                singleLine = true,
            )

            // "All countries / Global" option.
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        onLocationSelected("", "", false)
                        onDismiss()
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.LocationOn, contentDescription = null, tint = p.secondaryText, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(8.dp))
                Text("All countries / Global", modifier = Modifier.weight(1f), color = p.primaryText)
                if (selectedCode.isBlank() && !includeGlobalRemote) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = p.accentPill)
                }
            }

            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable {
                        onLocationSelected("", "", true)
                        onDismiss()
                    }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.LocationOn, contentDescription = null, tint = p.secondaryText, modifier = Modifier.size(16.dp))
                Spacer(Modifier.size(8.dp))
                Text("Remote", modifier = Modifier.weight(1f), color = p.primaryText)
                if (includeGlobalRemote) {
                    Icon(Icons.Filled.Check, contentDescription = null, tint = p.accentPill)
                }
            }

            LazyColumn(Modifier.height(320.dp)) {
                items(filtered, key = { it.code }) { country ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onLocationSelected(country.code, "", false)
                                onDismiss()
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(country.code, style = MaterialTheme.typography.labelSmall, color = p.secondaryText, modifier = Modifier.size(36.dp))
                        Text(country.name, modifier = Modifier.weight(1f), color = p.primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (country.code == selectedCode) {
                            Icon(Icons.Filled.Check, contentDescription = null, tint = p.accentPill)
                        }
                    }
                }
            }

            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text("Close")
            }
        }
    }
}

private fun detectLocation(
    context: Context,
    scope: kotlinx.coroutines.CoroutineScope,
    setDetecting: (Boolean) -> Unit,
    setStatus: (String?) -> Unit,
    onResult: (String, String) -> Unit,
) {
    setDetecting(true)
    setStatus(null)
    scope.launch {
        val result: Pair<String, String>? = withContext(Dispatchers.IO) {
            runCatching {
                val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
                var loc = manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    ?: manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                if (loc == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    loc = suspendCancellableCoroutine { cont ->
                        runCatching {
                            manager.getCurrentLocation(
                                LocationManager.NETWORK_PROVIDER,
                                null,
                                ContextCompat.getMainExecutor(context),
                            ) { l -> cont.resume(l) }
                        }.onFailure { cont.resume(null) }
                    }
                }
                if (loc == null) return@runCatching null
                val geocoder = Geocoder(context, Locale.getDefault())
                val address: Address? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    suspendCancellableCoroutine { cont ->
                        geocoder.getFromLocation(
                            loc.latitude,
                            loc.longitude,
                            1,
                            object : Geocoder.GeocodeListener {
                                override fun onGeocode(addresses: MutableList<Address>) {
                                    cont.resume(addresses.firstOrNull())
                                }

                                override fun onError(errorMessage: String?) {
                                    cont.resume(null)
                                }
                            },
                        )
                    }
                } else {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()
                }
                address?.countryCode?.takeIf { it.isNotBlank() }?.let { code ->
                    code.uppercase() to (address.locality ?: address.subAdminArea ?: "")
                }
            }.getOrNull()
        }
        setDetecting(false)
        if (result == null) {
            setStatus("Couldn't detect location — pick a country below")
        } else {
            onResult(result.first, result.second)
        }
    }
}