package com.d5rg.musicplayer.overlay

import android.app.Service
import android.content.Intent
import android.os.IBinder

class FloatingPlayerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}
