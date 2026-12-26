package com.apex.agent

import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

class ApexQuickTileService : TileService() {
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ApexOverlayService::class.java).apply {
            action = ApexOverlayService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }
}
