package com.dakareminder.app.auth

import android.app.Service
import android.content.Intent
import android.os.IBinder

class DakaSyncService : Service() {

    private var syncAdapter: DakaSyncAdapter? = null

    override fun onCreate() {
        super.onCreate()
        syncAdapter = DakaSyncAdapter(applicationContext, true)
    }

    override fun onBind(intent: Intent?): IBinder {
        return syncAdapter!!.syncAdapterBinder
    }
}
