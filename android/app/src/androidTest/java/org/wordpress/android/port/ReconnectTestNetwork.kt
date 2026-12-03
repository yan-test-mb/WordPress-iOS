package org.wordpress.android.port

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

internal fun ComposeTestRule.withNetworkDisabled(block: (reconnect: () -> Unit) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val device = UiDevice.getInstance(instrumentation)
    val connectivity = checkNotNull(instrumentation.targetContext.getSystemService(ConnectivityManager::class.java))
    val previousMode = device.executeShellCommand("settings get global captive_portal_mode").trim()
    fun disconnect() {
        device.executeShellCommand("svc data disable")
        device.executeShellCommand("svc wifi disable")
        waitUntil(15_000) { connectivity.activeNetwork == null }
    }
    fun enableRadios() {
        device.executeShellCommand("svc wifi enable")
        device.executeShellCommand("svc data enable")
    }

    // Keep real network callbacks without requiring public HTTP(S) probes to reach the internet.
    device.executeShellCommand("settings put global captive_portal_mode 0")
    try {
        disconnect()
        block {
            enableRadios()
            waitUntil("default network is validated", 25_000) {
                connectivity.getNetworkCapabilities(connectivity.activeNetwork)
                    ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            }
        }
    } finally {
        try {
            disconnect()
        } finally {
            if (previousMode == "null") {
                device.executeShellCommand("settings delete global captive_portal_mode")
            } else {
                device.executeShellCommand("settings put global captive_portal_mode $previousMode")
            }
            enableRadios()
        }
    }
}
