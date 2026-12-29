package com.air.proxy.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import com.air.proxy.data.AirStore
import com.air.proxy.vpn.AirVpnService

class MainActivity : ComponentActivity() {

    private lateinit var store: AirStore
    private val vpnState = mutableStateOf(AirVpnService.STATE_IDLE)
    private val vpnMessage = mutableStateOf("未连接")

    private val vpnPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            launchVpnService()
        }
    }

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            vpnState.value = intent.getStringExtra(AirVpnService.EXTRA_STATE) ?: AirVpnService.STATE_IDLE
            vpnMessage.value = intent.getStringExtra(AirVpnService.EXTRA_MESSAGE) ?: ""
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        store = AirStore(this)
        requestRuntimePermissions()

        ContextCompat.registerReceiver(
            this,
            stateReceiver,
            IntentFilter(AirVpnService.ACTION_STATE),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setContent {
            val colorScheme = if (isSystemInDarkTheme()) {
                dynamicDarkColorScheme(this)
            } else {
                dynamicLightColorScheme(this)
            }
            MaterialTheme(colorScheme = colorScheme) {
                AirApp(
                    store = store,
                    vpnState = vpnState.value,
                    vpnMessage = vpnMessage.value,
                    onToggleVpn = { toggleVpn() }
                )
            }
        }
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(stateReceiver) }
        super.onDestroy()
    }

    private fun toggleVpn() {
        if (vpnState.value == AirVpnService.STATE_CONNECTED || vpnState.value == AirVpnService.STATE_CONNECTING) {
            startService(Intent(this, AirVpnService::class.java).setAction(AirVpnService.ACTION_STOP))
            return
        }
        val prep = VpnService.prepare(this)
        if (prep != null) {
            vpnPermLauncher.launch(prep)
        } else {
            launchVpnService()
        }
    }

    private fun launchVpnService() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, AirVpnService::class.java).setAction(AirVpnService.ACTION_START)
        )
    }

    private fun requestRuntimePermissions() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= 37) {
            val localNet = "android.permission.ACCESS_LOCAL_NETWORK"
            if (ContextCompat.checkSelfPermission(this, localNet) != PackageManager.PERMISSION_GRANTED) {
                perms += localNet
            }
        }
        if (perms.isNotEmpty()) {
            permLauncher.launch(perms.toTypedArray())
        }
    }
}
