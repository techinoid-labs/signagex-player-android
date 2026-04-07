package com.signagex.ai.info

import android.os.Environment
import android.os.StatFs
import com.signagex.ai.data.model.StorageInfo

class StorageInfoCollector {

    companion object {
        private const val BYTES_IN_MB = 1024.0 * 1024.0
    }

    fun getStorageInfo(): StorageInfo {
        val stat = StatFs(Environment.getDataDirectory().path)
        val totalBytes = stat.totalBytes
        val availableBytes = stat.availableBytes

        return StorageInfo(
            totalStorage = "%.2f MB".format(totalBytes / BYTES_IN_MB),
            availableStorage = "%.2f MB".format(availableBytes / BYTES_IN_MB)
        )
    }
}
