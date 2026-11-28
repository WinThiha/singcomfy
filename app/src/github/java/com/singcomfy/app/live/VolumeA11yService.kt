package com.singcomfy.app.live

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.media.AudioManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Does nothing with screen content. Its only purpose is the "accessibility volume" flag, which
 * gives SingComfy its own independent audio stream. Live FX plays the processed sound on that stream
 * while the original media stream is muted, so you only hear the pitch-shifted / EQ-adjusted version.
 * While Live FX is on it also turns the volume buttons into karaoke volume buttons.
 */
class VolumeA11yService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onServiceConnected() {
        super.onServiceConnected()
        _connected.value = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        _connected.value = false
        onDisconnected?.invoke()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        _connected.value = false
        onDisconnected?.invoke()
        super.onDestroy()
    }

    /**
     * While Live FX runs, the original media stream is muted, so the normal volume buttons would
     * fight with it. Instead, the buttons adjust SingComfy's karaoke output directly. Only the two
     * volume keys are ever looked at, and only while Live FX is on; everything else passes through.
     */
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        if (!LiveFx.interceptsVolumeKeys()) return false
        val am = getSystemService(AudioManager::class.java)
        if (am.mode != AudioManager.MODE_NORMAL) return false // calls / ringing: leave alone
        if (event.action == KeyEvent.ACTION_DOWN) LiveFx.nudgeVolume(if (code == KeyEvent.KEYCODE_VOLUME_UP) 1 else -1)
        return true
    }

    companion object {
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()

        @Volatile
        var onDisconnected: (() -> Unit)? = null

        fun isConnected(): Boolean = _connected.value

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, VolumeA11yService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        fun isActive(context: Context): Boolean = isConnected() && isEnabled(context)
    }
}
