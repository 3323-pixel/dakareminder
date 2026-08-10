package com.dakareminder.app.auth

import android.app.Service
import android.content.Intent
import android.os.IBinder

class DakaAuthService : Service() {

    private var authenticator: DakaAuthenticator? = null

    override fun onCreate() {
        super.onCreate()
        authenticator = DakaAuthenticator(this)
    }

    override fun onBind(intent: Intent?): IBinder {
        return authenticator!!.iBinder
    }
}
