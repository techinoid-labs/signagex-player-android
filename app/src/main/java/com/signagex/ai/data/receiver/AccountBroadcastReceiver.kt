package com.signagex.ai.data.receiver

import android.accounts.AccountManager
import android.accounts.AccountManager.LOGIN_ACCOUNTS_CHANGED_ACTION
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.signagex.ai.data.mqtt.AccountManagerHelper
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE

class AccountRemovedBroadcaster(private val listener: AccountReceiver) : BroadcastReceiver() {
    private val TAG = "AccountRemovedBroadcaster"
    private lateinit var mPref: SharedPrefsHelper

    interface AccountReceiver {
        fun onAccountRemoved()
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == LOGIN_ACCOUNTS_CHANGED_ACTION) {
            listener.onAccountRemoved()
            val accountManager = AccountManager.get(context)

               val accounts = accountManager.getAccountsByType(AccountManagerHelper.ACCOUNT_TYPE)
               val topic = mPref.getString(PREF_DEVICE_CODE)

               if (topic != null) publishText(topic)
        }
    }

    fun publishText(topic: String) {

        /*val messageJson = JSONObject().apply {
            put("action", "account_deleted")

        }
        val message = messageJson.toString()
        mqttClientHelper.publish(topic, message, onSuccess = {
            Log.d("MqttClientService", "Message successfully published to topic: $topic")
        }, onFailed = {
            Log.e("MqttClientService", "Failed to publish message to topic: $topic")
        })*/
    }


    fun register(context: Context) {
        val intentFilter = IntentFilter(LOGIN_ACCOUNTS_CHANGED_ACTION)
        context.registerReceiver(this, intentFilter)
    }

    fun unregisterReceiver(context: Context) {
        context.unregisterReceiver(this)
    }
}
