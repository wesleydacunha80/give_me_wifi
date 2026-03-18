package com.example.givemewifi

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.givemewifi.ui.theme.GiveMeWifiTheme

class MainActivity : ComponentActivity() {

    private val wifiScanViewModel: WifiScanViewModel by viewModels()
    private var requestedScreen by mutableStateOf<AppScreen?>(null)
    private var pendingServiceStartNetwork by mutableStateOf<WifiNetwork?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ShizukuManager.initialize(applicationContext)
        requestedScreen = requestedScreenFromIntent(intent)

        val permissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            wifiScanViewModel.setLocationPermission(granted)
            if (granted) {
                wifiScanViewModel.scanNearby()
            }
        }

        val notificationPermissionLauncher = registerForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { granted ->
            if (granted) {
                continuePendingServiceStart()
            } else {
                pendingServiceStartNetwork = null
            }
        }

        setContent {
            val serviceState by ServiceStateRepository.state.collectAsStateWithLifecycle()
            val shizukuState by ShizukuManager.state.collectAsStateWithLifecycle()

            LaunchedEffect(
                shizukuState.isReady,
                shizukuState.permissionDenied,
                pendingServiceStartNetwork
            ) {
                if (
                    pendingServiceStartNetwork != null &&
                    hasNotificationPermission() &&
                    (shizukuState.isReady || shizukuState.permissionDenied)
                ) {
                    continuePendingServiceStart()
                }
            }

            GiveMeWifiTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    GiveMeWifiApp(
                        serviceState = serviceState,
                        uiState = wifiScanViewModel.uiState,
                        requestedScreen = requestedScreen,
                        onNavigationRequestHandled = { requestedScreen = null },
                        onRefreshDeviceState = {
                            wifiScanViewModel.refreshDeviceState(
                                hasFineLocationPermission = hasFineLocationPermission()
                            )
                        },
                        onStartScan = {
                            if (hasFineLocationPermission()) {
                                wifiScanViewModel.setLocationPermission(true)
                                wifiScanViewModel.scanNearby()
                            } else {
                                permissionLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
                            }
                        },
                        onOpenAppSettings = {
                            startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", packageName, null)
                                )
                            )
                        },
                        onOpenLocationSettings = {
                            startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                        },
                        onStartLoop = { network ->
                            pendingServiceStartNetwork = network
                            if (!hasNotificationPermission()) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                continuePendingServiceStart()
                            }
                        },
                        onStopLoop = {
                            startService(
                                Intent(this, LoopForegroundService::class.java).apply {
                                    action = LoopForegroundService.ACTION_STOP
                                }
                            )
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestedScreen = requestedScreenFromIntent(intent)
    }

    private fun hasFineLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun hasNotificationPermission(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun startLoopService(network: WifiNetwork) {
        val securityMode = network.securityMode ?: return
        startForegroundService(
            this,
            Intent(this, LoopForegroundService::class.java).apply {
                action = LoopForegroundService.ACTION_START
                putExtra(LoopForegroundService.EXTRA_NETWORK_NAME, network.displayName)
                putExtra(LoopForegroundService.EXTRA_NETWORK_SSID, network.rawSsid)
                putExtra(LoopForegroundService.EXTRA_NETWORK_BSSID, network.bssid)
                putExtra(LoopForegroundService.EXTRA_NETWORK_MODE, securityMode.shellValue)
            }
        )
        requestedScreen = AppScreen.ServiceStatus
    }

    private fun continuePendingServiceStart() {
        val network = pendingServiceStartNetwork ?: return
        val shizukuState = ShizukuManager.state.value

        when {
            !hasNotificationPermission() -> Unit
            shizukuState.isReady -> {
                startLoopService(network)
                pendingServiceStartNetwork = null
            }

            !shizukuState.isInstalled || !shizukuState.isRunning -> {
                ServiceStateRepository.stop(
                    lastCode = null,
                    statusMessage = "Service could not start.",
                    lastError = shizukuState.statusMessage
                )
                requestedScreen = AppScreen.ServiceStatus
                pendingServiceStartNetwork = null
            }

            shizukuState.permissionDenied -> {
                ServiceStateRepository.stop(
                    lastCode = null,
                    statusMessage = "Service could not start.",
                    lastError = "Grant Shizuku permission in the Shizuku app and try again."
                )
                requestedScreen = AppScreen.ServiceStatus
                pendingServiceStartNetwork = null
            }

            else -> {
                ShizukuManager.requestPermission()
            }
        }
    }

    private fun requestedScreenFromIntent(intent: Intent?): AppScreen? {
        return if (intent?.getBooleanExtra(EXTRA_OPEN_SERVICE_STATUS, false) == true) {
            AppScreen.ServiceStatus
        } else {
            null
        }
    }

    companion object {
        const val EXTRA_OPEN_SERVICE_STATUS = "extra_open_service_status"
    }
}

private enum class AppScreen {
    Home,
    NearbyNetworks,
    NetworkDetails,
    ServiceStatus
}

@Composable
private fun GiveMeWifiApp(
    serviceState: LoopServiceState,
    uiState: WifiScanUiState,
    requestedScreen: AppScreen?,
    onNavigationRequestHandled: () -> Unit,
    onRefreshDeviceState: () -> Unit,
    onStartScan: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    onStartLoop: (WifiNetwork) -> Unit,
    onStopLoop: () -> Unit,
    modifier: Modifier = Modifier
) {
    var currentScreen by rememberSaveable { mutableStateOf(AppScreen.Home) }
    var selectedNetwork by remember { mutableStateOf<WifiNetwork?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(requestedScreen) {
        if (requestedScreen != null) {
            currentScreen = requestedScreen
            onNavigationRequestHandled()
        }
    }

    LaunchedEffect(serviceState.isRunning, requestedScreen, currentScreen) {
        if (
            requestedScreen == null &&
            serviceState.isRunning &&
            currentScreen == AppScreen.Home
        ) {
            currentScreen = AppScreen.ServiceStatus
        }
    }

    DisposableEffect(lifecycleOwner, onRefreshDeviceState) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                onRefreshDeviceState()
            }
        }

        lifecycleOwner.lifecycle.addObserver(observer)
        onRefreshDeviceState()

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    when (currentScreen) {
        AppScreen.Home -> HomeScreen(
            modifier = modifier,
            onScanNearby = {
                currentScreen = AppScreen.NearbyNetworks
                onStartScan()
            }
        )

        AppScreen.NearbyNetworks -> {
            BackHandler {
                currentScreen = AppScreen.Home
            }

            NearbyNetworksScreen(
                uiState = uiState,
                onBack = { currentScreen = AppScreen.Home },
                onScanAgain = onStartScan,
                onSelectNetwork = { network ->
                    selectedNetwork = network
                    currentScreen = AppScreen.NetworkDetails
                },
                onOpenAppSettings = onOpenAppSettings,
                onOpenLocationSettings = onOpenLocationSettings,
                modifier = modifier
            )
        }

        AppScreen.NetworkDetails -> {
            BackHandler {
                currentScreen = AppScreen.NearbyNetworks
            }

            selectedNetwork?.let { network ->
                NetworkDetailsScreen(
                    network = network,
                    onBack = { currentScreen = AppScreen.NearbyNetworks },
                    onStart = { onStartLoop(network) },
                    modifier = modifier
                )
            } ?: EmptyState(
                title = "No network selected",
                message = "Pick a nearby Wi-Fi access point to continue.",
                primaryActionLabel = "Back to Networks",
                onPrimaryAction = { currentScreen = AppScreen.NearbyNetworks },
                paddingValues = PaddingValues(0.dp)
            )
        }

        AppScreen.ServiceStatus -> {
            val backDestination = when {
                selectedNetwork != null -> AppScreen.NetworkDetails
                uiState.networks.isNotEmpty() -> AppScreen.NearbyNetworks
                else -> AppScreen.Home
            }

            BackHandler {
                currentScreen = backDestination
            }

            ServiceStatusScreen(
                serviceState = serviceState,
                onBack = { currentScreen = backDestination },
                onStop = onStopLoop,
                modifier = modifier
            )
        }
    }
}
@Composable
private fun HomeScreen(
    onScanNearby: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Give Me Wifi",
            style = MaterialTheme.typography.displaySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center
        )
        Button(
            onClick = onScanNearby,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.padding(top = 24.dp)
        ) {
            Text(text = "Scan Nearby")
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NearbyNetworksScreen(
    uiState: WifiScanUiState,
    onBack: () -> Unit,
    onScanAgain: () -> Unit,
    onSelectNetwork: (WifiNetwork) -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenLocationSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Nearby Networks") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        when {
            !uiState.hasLocationPermission -> EmptyState(
                title = "Location permission needed",
                message = "Android requires location permission to read nearby Wi-Fi scan results.",
                primaryActionLabel = "Allow Access",
                onPrimaryAction = onScanAgain,
                secondaryActionLabel = "Open Settings",
                onSecondaryAction = onOpenAppSettings,
                paddingValues = paddingValues
            )

            !uiState.isLocationEnabled -> EmptyState(
                title = "Turn on location services",
                message = "Wi-Fi scan results stay empty until device location services are enabled.",
                primaryActionLabel = "Open Location Settings",
                onPrimaryAction = onOpenLocationSettings,
                secondaryActionLabel = "Try Again",
                onSecondaryAction = onScanAgain,
                paddingValues = paddingValues
            )

            uiState.isScanning && uiState.networks.isEmpty() -> LoadingState(paddingValues = paddingValues)

            uiState.networks.isEmpty() -> EmptyState(
                title = "No networks found",
                message = uiState.statusMessage ?: "No nearby access points are visible right now.",
                primaryActionLabel = "Scan Again",
                onPrimaryAction = onScanAgain,
                paddingValues = paddingValues
            )

            else -> NetworksList(
                uiState = uiState,
                onScanAgain = onScanAgain,
                onSelectNetwork = onSelectNetwork,
                paddingValues = paddingValues
            )
        }
    }
}

@Composable
private fun LoadingState(paddingValues: PaddingValues) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            CircularProgressIndicator()
            Text(
                text = "Scanning for nearby Wi-Fi...",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }
}

@Composable
private fun EmptyState(
    title: String,
    message: String,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    paddingValues: PaddingValues,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(paddingValues)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 12.dp, bottom = 24.dp)
            )
            Button(onClick = onPrimaryAction) {
                Text(primaryActionLabel)
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                OutlinedButton(
                    onClick = onSecondaryAction,
                    modifier = Modifier.padding(top = 12.dp)
                ) {
                    Text(secondaryActionLabel)
                }
            }
        }
    }
}

@Composable
private fun NetworksList(
    uiState: WifiScanUiState,
    onScanAgain: () -> Unit,
    onSelectNetwork: (WifiNetwork) -> Unit,
    paddingValues: PaddingValues
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(paddingValues),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${uiState.networks.size} access points nearby",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (uiState.statusMessage != null) {
                        Text(
                            text = uiState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.padding(horizontal = 8.dp))
                OutlinedButton(onClick = onScanAgain) {
                    Text(if (uiState.isScanning) "Scanning..." else "Scan Again")
                }
            }
        }

        items(uiState.networks, key = { it.bssid }) { network ->
            NetworkCard(
                network = network,
                onClick = { onSelectNetwork(network) }
            )
        }
    }
}

@Composable
private fun NetworkCard(
    network: WifiNetwork,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = network.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = network.capabilities,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            Text(
                text = "Signal ${network.signalDescription}  •  ${network.frequency} MHz",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp)
            )
            Text(
                text = network.bssid,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NetworkDetailsScreen(
    network: WifiNetwork,
    onBack: () -> Unit,
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showUnsupportedDialog by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Network Details") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        },
        contentWindowInsets = WindowInsets.navigationBars
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(20.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    text = network.displayName,
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Review this access point before continuing.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                NetworkInfoCard(label = "Security", value = network.capabilities)
                NetworkInfoCard(label = "Mode", value = network.securityModeLabel)
                NetworkInfoCard(label = "Signal", value = network.signalDescription)
                NetworkInfoCard(label = "Frequency", value = "${network.frequency} MHz")
                NetworkInfoCard(label = "BSSID", value = network.bssid)
            }

            Button(
                onClick = {
                    if (network.supportsServiceLoop) {
                        onStart()
                    } else {
                        showUnsupportedDialog = true
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Text("Start!")
            }
        }
    }

    if (showUnsupportedDialog) {
        AlertDialog(
            onDismissRequest = { showUnsupportedDialog = false },
            title = { Text("Unsupported Network") },
            text = { Text("Only WPA2 and WPA3 networks are supported.") },
            confirmButton = {
                TextButton(onClick = { showUnsupportedDialog = false }) {
                    Text("OK")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ServiceStatusScreen(
    serviceState: LoopServiceState,
    onBack: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Service Status") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        },
        contentWindowInsets = WindowInsets.navigationBars
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(20.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    text = if (serviceState.isRunning) {
                        "Service is running"
                    } else {
                        "Service is not running"
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = serviceState.statusMessage,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                serviceState.networkName?.let {
                    NetworkInfoCard(label = "Network", value = it)
                }

                serviceState.networkBssid?.let {
                    NetworkInfoCard(label = "BSSID", value = it)
                }

                serviceState.networkMode?.let {
                    NetworkInfoCard(label = "Mode", value = it.uppercase())
                }

                NetworkInfoCard(
                    label = "Current code",
                    value = serviceState.currentCode ?: "----"
                )

                serviceState.successfulCode?.let {
                    NetworkInfoCard(label = "Successful code", value = it)
                }

                serviceState.lastError?.let {
                    NetworkInfoCard(label = "Last error", value = it)
                }
            }

            if (serviceState.isRunning) {
                OutlinedButton(
                    onClick = onStop,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop Service")
                }
            }
        }
    }
}

@Composable
private fun NetworkInfoCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Preview(showBackground = true, showSystemUi = true)
@Composable
private fun GiveMeWifiPreview() {
    GiveMeWifiTheme {
        val previewState = remember {
            WifiScanUiState(
                hasLocationPermission = true,
                isLocationEnabled = true,
                networks = listOf(
                    WifiNetwork(
                        rawSsid = "Office Guest",
                        displayName = "Office Guest",
                        bssid = "28:6D:97:2A:11:09",
                        capabilities = "WPA2-PSK-CCMP",
                        level = -54,
                        frequency = 5180,
                        securityMode = WifiSecurityMode.Wpa2
                    ),
                    WifiNetwork(
                        rawSsid = "",
                        displayName = "(hidden network)",
                        bssid = "90:AF:3B:80:4E:33",
                        capabilities = "Open",
                        level = -71,
                        frequency = 2412,
                        securityMode = null
                    )
                )
            )
        }

        NearbyNetworksScreen(
            uiState = previewState,
            onBack = {},
            onScanAgain = {},
            onSelectNetwork = {},
            onOpenAppSettings = {},
            onOpenLocationSettings = {}
        )
    }
}
