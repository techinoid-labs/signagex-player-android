package com.signagex.ai.info

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices

class LocationInfoCollector(private val context: Context) {

    companion object {
        private const val TAG = "LocationInfoCollector"
        private const val LOCATION_PERMISSION_REQUEST_CODE = 101
    }

    fun getLocation(callback: (Double?, Double?) -> Unit) {
        if (context !is Activity) {
            Log.e(TAG, "Context is not an instance of Activity")
            callback(null, null)
            return
        }

        if (!hasLocationPermission()) {
            requestLocationPermission()
            callback(null, null)
            return
        }

        val fusedLocationClient = LocationServices.getFusedLocationProviderClient(context)
        fusedLocationClient.lastLocation
            ?.addOnSuccessListener { location ->
                callback(location?.latitude, location?.longitude)
            }
            ?.addOnFailureListener { e ->
                Log.e(TAG, "Failed to get location", e)
                callback(null, null)
            }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestLocationPermission() {
        if (context is Activity) {
            ActivityCompat.requestPermissions(
                context,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                LOCATION_PERMISSION_REQUEST_CODE
            )
        }
    }
}
