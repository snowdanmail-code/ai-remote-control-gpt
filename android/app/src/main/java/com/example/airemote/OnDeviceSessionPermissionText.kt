package com.example.airemote

import android.content.Context

internal object OnDeviceSessionPermissionText {
    fun current(context: Context): String = SessionPermissionText.render(
        OperatorStopStore.isStopped(context),LiveGamePermissionGate.permitted(),FrameStore.isCapturing,
        LiveGamePermissionGate.packageName()?.let {
            LiveGamePermissionGate.permitsVirtualChipActions(it,FrameStore.captureEpoch)
        } == true,LiveForegroundProbe.connected())
}
