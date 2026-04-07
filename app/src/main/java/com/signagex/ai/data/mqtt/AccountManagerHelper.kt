package com.signagex.ai.data.mqtt

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.util.Log

object AccountManagerHelper {

    const val ACCOUNT_TYPE = "com.techinoid.norwinsol.ACCOUNT_TYPE"

    fun addAccount(
        context: Context,
        organisationName: String,
        email: String,
        deviceModel: String,
        playerCode: String
    ) {
        val accountManager = AccountManager.get(context)


        val accountName = "${organisationName} - ${playerCode} - ${deviceModel} (${email})"

        val existingAccounts = accountManager.getAccountsByType(ACCOUNT_TYPE)
        val accountExists = existingAccounts.any { it.name == accountName }

        if (accountExists) {
            Log.d("AccountManagerHelper", "Account with email $accountName already exists.")
            return
        }
        val account = Account(accountName, ACCOUNT_TYPE)
        val result = accountManager.addAccountExplicitly(account, null, null)



        if (result) {
            Log.d("AccountManagerHelper", "Account created successfully.")

            accountManager.setUserData(account, "organisationName", organisationName)
            accountManager.setUserData(account, "deviceModel", deviceModel)
            accountManager.setUserData(account, "playerCode", playerCode)


            Log.d(
                "AccountManagerHelper",
                "Organisation Name: $organisationName, Email: $email, Device Name: $deviceModel, Player Code: $playerCode"
            )
        } else {
            Log.e("AccountManagerHelper", "Failed to create account.")
        }
    }
}