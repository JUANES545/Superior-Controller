package com.example.superiorcontroller

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.example.superiorcontroller.ui.GamepadScreen
import com.example.superiorcontroller.ui.OnboardingScreen
import com.example.superiorcontroller.ui.theme.SuperiorControllerTheme
import com.example.superiorcontroller.viewmodel.GamepadViewModel

class MainActivity : ComponentActivity() {

    private val gamepadViewModel: GamepadViewModel by viewModels()
    private val discoverable = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
    private var permissionsGranted by mutableStateOf(false)

    private fun requestDiscovery() {
        discoverable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
            .putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300))
    }

    private fun logLifecycle(event: String) {
        val state = gamepadViewModel.diagnosticState()
        Log.d("GamepadDebug", "LIFECYCLE: $event | $state")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        gamepadViewModel.currentLifecycleState = "CREATED"
        logLifecycle("onCreate (savedState=${savedInstanceState != null})")
        enableEdgeToEdge()

        setContent {
            SuperiorControllerTheme {
                val onboardingDone by gamepadViewModel.onboardingCompleted.collectAsState()

                if (!onboardingDone) {
                    OnboardingScreen(onFinished = { gamepadViewModel.completeOnboarding() })
                } else {
                    val permissionLauncher = rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestMultiplePermissions()
                    ) {
                        // While paused, onResume handles the result and returns from system settings.
                        if (lifecycle.currentState == Lifecycle.State.RESUMED) {
                            permissionsGranted = hasBluetoothPermissions()
                        }
                    }

                    LaunchedEffect(permissionsGranted) {
                        if (permissionsGranted) gamepadViewModel.initializeBluetooth()
                    }

                    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                        GamepadScreen(
                            viewModel = gamepadViewModel,
                            permissionsGranted = permissionsGranted,
                            onMakeDiscoverable = ::requestDiscovery,
                            onRequestPermissions = { permissionLauncher.launch(bluetoothPermissions()) },
                            modifier = Modifier.padding(innerPadding)
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        gamepadViewModel.currentLifecycleState = "STARTED"
        logLifecycle("onStart")
    }

    override fun onResume() {
        super.onResume()
        gamepadViewModel.currentLifecycleState = "RESUMED"
        gamepadViewModel.hidManager.foreground = true
        gamepadViewModel.control.requestDiscovery = ::requestDiscovery
        val alreadyGranted = permissionsGranted
        permissionsGranted = hasBluetoothPermissions()
        logLifecycle("onResume")
        if (alreadyGranted && permissionsGranted && gamepadViewModel.onboardingCompleted.value) {
            gamepadViewModel.recoverConnection()
        }
    }

    override fun onPause() {
        gamepadViewModel.hidManager.foreground = false
        gamepadViewModel.control.requestDiscovery = null
        gamepadViewModel.currentLifecycleState = "PAUSED"
        logLifecycle("onPause")
        super.onPause()
    }

    override fun onStop() {
        gamepadViewModel.currentLifecycleState = "STOPPED"
        logLifecycle("onStop")
        super.onStop()
    }

    override fun onDestroy() {
        gamepadViewModel.currentLifecycleState = "DESTROYED"
        logLifecycle("onDestroy (isFinishing=$isFinishing)")
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Log.d("GamepadDebug",
            "CONFIG_CHANGED: keyboard=${newConfig.keyboard} " +
            "keyboardHidden=${newConfig.keyboardHidden} " +
            "navigation=${newConfig.navigation} " +
            "orientation=${newConfig.orientation} " +
            "uiMode=${newConfig.uiMode} | ${gamepadViewModel.diagnosticState()}"
        )
    }

    // ── Hardware gamepad event capture ────────────────────────────────

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && gamepadViewModel.processHardwareKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && gamepadViewModel.processHardwareKeyEvent(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && gamepadViewModel.processHardwareMotionEvent(event)) return true
        return super.onGenericMotionEvent(event)
    }

    // ── Permissions ──────────────────────────────────────────────────

    private fun hasBluetoothPermissions(): Boolean =
        bluetoothPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    companion object {
        fun bluetoothPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE
                )
            } else {
                arrayOf(
                    Manifest.permission.BLUETOOTH,
                    Manifest.permission.BLUETOOTH_ADMIN
                )
            }
    }
}
