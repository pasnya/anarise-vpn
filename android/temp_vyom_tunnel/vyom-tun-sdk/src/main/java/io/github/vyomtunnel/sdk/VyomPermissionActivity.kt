package io.github.vyomtunnel.sdk

import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class VyomPermissionActivity : AppCompatActivity() {

    private val requestVpn = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) {
            startVpnIfConfigExists()
        }
        finish()
    }

    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        requestVpnPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            requestNotification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestVpnPermission()
        }
    }

    // This activity is opened to ask for permissions; a failure here should close it
    // quietly instead of crashing the app.
    private fun requestVpnPermission() {
        try {
            val intent = VpnService.prepare(this)
            if (intent != null) {
                requestVpn.launch(intent)
            } else {
                startVpnIfConfigExists()
                finish()
            }
        } catch (e: Throwable) {
            android.util.Log.e("VyomPermission", "VPN permission request failed", e)
            finish()
        }
    }

    private fun startVpnIfConfigExists() {
        val lastConfig = runCatching { VyomVpnManager.getLastConfig(this) }.getOrNull()
        if (lastConfig != null) {
            VyomVpnManager.start(this, lastConfig, intent.getStringArrayListExtra("smart").orEmpty())
        }
    }
}