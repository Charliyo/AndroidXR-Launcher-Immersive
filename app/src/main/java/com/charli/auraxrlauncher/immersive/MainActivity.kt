package com.charli.auraxrlauncher.immersive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import kotlin.math.abs
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.xr.runtime.Session
import androidx.xr.runtime.SessionCreateSuccess
import androidx.xr.scenecore.scene
import com.charli.auraxrlauncher.immersive.adb.AutoWifiAdbManager
import com.charli.auraxrlauncher.immersive.data.AppStateRepository
import com.charli.auraxrlauncher.immersive.spatial.HolographicLauncherScene

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "AuraXRLauncherHolo"
        const val PERMISSION_HAND_TRACKING = "android.permission.HAND_TRACKING"
        const val PERMISSION_HEAD_TRACKING = "android.permission.HEAD_TRACKING"
    }

    private var xrSession: Session? = null
    private var holoScene: HolographicLauncherScene? = null
    private val statusText = mutableStateOf("Preparing Jetpack XR holographic orbs…")
    private val fullSpaceAvailable = mutableStateOf(false)

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownTimeMs = 0L
    private var longPressHandled = false

    private val xrPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        Log.i(TAG, "XR permission results: $results")
        if (results.values.any { it }) {
            holoScene?.refresh()
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            AppStateRepository.clearIconCache()
            AppStateRepository.refreshInstalledApps(context)
        }
    }

    private val dismissReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            moveTaskToBack(true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        AppStateRepository.loadServicePrefs(this)
        AppStateRepository.refreshInstalledApps(this)
        AppStateRepository.refreshUsageStats(this)
        AutoWifiAdbManager.loadPrefs(this)
        AutoWifiAdbManager.evaluateNow(this)

        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        registerReceiver(packageReceiver, pkgFilter, RECEIVER_EXPORTED)
        registerReceiver(
            dismissReceiver,
            IntentFilter(AppStateRepository.ACTION_DISMISS_LAUNCHER),
            RECEIVER_NOT_EXPORTED,
        )

        val missingPerms = listOf(PERMISSION_HAND_TRACKING, PERMISSION_HEAD_TRACKING).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missingPerms.isNotEmpty()) {
            xrPermissionsLauncher.launch(missingPerms.toTypedArray())
        }

        initJetpackXr()

        setContent {
            // Minimal fallback surface shown only if running in Home Space before entering Full Space.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xDD0D1626))
                        .border(1.5.dp, Color(0xAA4EC9FF), RoundedCornerShape(28.dp))
                        .padding(28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "Aura XR Launcher — Holographic Mode",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = statusText.value,
                        color = Color(0xFFB8E2FF),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(18.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF1A4B7A))
                            .border(1.dp, Color(0xFF64D2FF), RoundedCornerShape(20.dp))
                            .clickable {
                                xrSession?.scene?.requestFullSpaceMode()
                                holoScene?.start()
                            }
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = if (fullSpaceAvailable.value) "Re-enter Holographic Mode" else "Enter Full Space Holographic Mode",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }

    private fun initJetpackXr() {
        runCatching {
            when (val result = Session.create(this)) {
                is SessionCreateSuccess -> {
                    val session = result.session
                    xrSession = session
                    fullSpaceAvailable.value = true
                    statusText.value = "Full Space active — look around for your 3D app orbs."
                    Log.i(TAG, "Jetpack XR Session created successfully")

                    val scene = HolographicLauncherScene(
                        activity = this,
                        scope = lifecycleScope,
                        session = session,
                        onLaunchApp = { pkg ->
                            AppStateRepository.launchApp(this@MainActivity, pkg)
                        },
                        onOpenAppInfo = { pkg ->
                            AppStateRepository.openAppInfo(this@MainActivity, pkg)
                        },
                        onOpenQuickSettings = {
                            AppStateRepository.openQuickSettings(this@MainActivity)
                        },
                        onCloseAllApps = {
                            AppStateRepository.closeAllApps(this@MainActivity)
                        },
                        onRefreshApps = {
                            AppStateRepository.clearIconCache()
                            AppStateRepository.refreshUsageStats(this@MainActivity)
                            AppStateRepository.refreshInstalledApps(this@MainActivity)
                        },
                        onOpenAccessibilitySettings = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onOpenUsageSettings = {
                            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
                        },
                    )
                    holoScene = scene
                    scene.start()
                }
                else -> {
                    statusText.value = "Jetpack XR session unavailable on this device: $result"
                    Log.w(TAG, "Session.create returned $result")
                }
            }
        }.onFailure {
            statusText.value = "Failed to initialize Jetpack XR: ${it.message}"
            Log.e(TAG, "Session.create threw", it)
        }
    }

    private fun isPuckInputEvent(ev: MotionEvent): Boolean {
        if (ev.isFromSource(InputDevice.SOURCE_TOUCHPAD) ||
            ev.isFromSource(InputDevice.SOURCE_MOUSE)
        ) {
            return true
        }
        val devName = ev.device?.name?.lowercase() ?: return false
        return devName.contains("padxr") ||
            devName.contains("iqs9150") ||
            devName.contains("trackpad") ||
            devName.contains("air mouse")
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val scene = holoScene
        if (scene != null && isPuckInputEvent(ev)) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = ev.rawX
                    touchDownY = ev.rawY
                    touchDownTimeMs = SystemClock.uptimeMillis()
                    longPressHandled = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(ev.rawX - touchDownX)
                    val dy = abs(ev.rawY - touchDownY)
                    val held = SystemClock.uptimeMillis() - touchDownTimeMs
                    if (!longPressHandled && held >= 650L && dx < 24f && dy < 24f) {
                        longPressHandled = true
                        if (!scene.triggerLaserLongPress()) {
                            scene.recenterLaser()
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val dx = ev.rawX - touchDownX
                    val dy = ev.rawY - touchDownY
                    val held = SystemClock.uptimeMillis() - touchDownTimeMs
                    if (longPressHandled) {
                        return true
                    }
                    if (abs(dy) > 90f && abs(dy) > abs(dx) * 1.5f) {
                        if (scene.nudgeSelectedOrbDistance(if (dy < 0f) 0.14f else -0.14f)) {
                            return true
                        }
                    }
                    if (abs(dx) > 110f && abs(dx) > abs(dy) * 1.5f) {
                        scene.cycleLayer(if (dx < 0f) 1 else -1)
                        return true
                    }
                    if (held < 350L && abs(dx) < 24f && abs(dy) < 24f) {
                        if (scene.triggerLaserClick()) return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
            (ev.actionButton and MotionEvent.BUTTON_PRIMARY) != 0
        ) {
            if (holoScene?.triggerLaserClick() == true) return true
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> {
                    if (holoScene?.triggerLaserClick() == true) return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    holoScene?.recenterLaser()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        AppStateRepository.isLauncherVisible.value = true
        AppStateRepository.refreshUsageStats(this)
        AppStateRepository.refreshInstalledApps(this)
        AutoWifiAdbManager.loadPrefs(this)
        AutoWifiAdbManager.evaluateNow(this)
        holoScene?.startPuckLaser()
    }

    override fun onPause() {
        holoScene?.stopPuckLaser()
        AppStateRepository.isLauncherVisible.value = false
        super.onPause()
    }

    override fun onDestroy() {
        holoScene?.dispose()
        holoScene = null
        runCatching { unregisterReceiver(packageReceiver) }
        runCatching { unregisterReceiver(dismissReceiver) }
        super.onDestroy()
    }
}
