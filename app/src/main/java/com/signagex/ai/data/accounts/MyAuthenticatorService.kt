package com.signagex.ai.data.accounts

import android.app.Service
import android.content.Intent
import android.os.IBinder


class MyAuthenticatorService : Service() {

    private lateinit var accountAuthenticator: MyAuthenticator

    override fun onCreate() {
        super.onCreate()
        accountAuthenticator = MyAuthenticator(this)
    }

    override fun onBind(intent: Intent?): IBinder {
        return accountAuthenticator.iBinder
    }
}