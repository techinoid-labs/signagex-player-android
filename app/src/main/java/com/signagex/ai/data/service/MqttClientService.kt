package com.signagex.ai.data.service

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationCompat.Builder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.google.gson.Gson
import com.signagex.ai.PlayerInformation
import com.signagex.ai.R
import com.signagex.ai.ResourceUsageCollector
import com.signagex.ai.data.mqtt.MqttClientHelper
import com.signagex.ai.data.mqtt.MqttMessageManager
import com.signagex.ai.data.projection.MediaProjectionApi
import com.signagex.ai.data.receiver.AccountRemovedBroadcaster
import com.signagex.ai.data.receiver.AccountRemovedBroadcaster.AccountReceiver
import com.signagex.ai.data.repository.Repository
import com.signagex.ai.data.repository.SharedPrefsHelper
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_CODE
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_DETAILS
import com.signagex.ai.data.repository.SharedPrefsHelper.Companion.PREF_DEVICE_PLAYLIST
import com.signagex.ai.data.screencapture.ScreenCaptureManager
import com.signagex.ai.domain.PlayerModel
import com.signagex.ai.ui.player.PlayerViewModel.Companion.MQTT_MESSAGE_RECEIVED
import com.signagex.ai.ui.player.PlayerViewModel.Companion.MQTT_MESSAGE_RECEIVED_DELETE_PLAYER
import com.signagex.ai.utils.LogEntry
import com.signagex.ai.utils.LogQueueManager
import com.signagex.ai.utils.RootUtil
import com.signagex.ai.utils.Utils
import com.signagex.ai.utils.Utils.isInternetAvailable
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import org.eclipse.paho.client.mqttv3.MqttException
import org.json.JSONObject
import retrofit2.Response
import javax.inject.Inject

@AndroidEntryPoint
class MqttClientService @Inject constructor() : Service(), AccountReceiver,
    MediaProjectionApi.IScreenCapture {
    private val TAG = "MqttClientService"
    private lateinit var playerInformation: PlayerInformation

    @Inject
    lateinit var mqttClientHelper: MqttClientHelper

    @Inject
    lateinit var mPref: SharedPrefsHelper

    @Inject
    lateinit var logManager: LogQueueManager

    private var logSendingJob: Job? = null

    private var resourceUsageCollector: ResourceUsageCollector? = null

    private lateinit var screenCaptureManager: ScreenCaptureManager
    private lateinit var mqttMessageManager: MqttMessageManager

    private var mediaProjectionApi: MediaProjectionApi? = null

    private var result_code: Int = -1
    private lateinit var data: Intent

    private val messagePublisher = MutableSharedFlow<Bitmap>(
        replay = 0, // Similar to PublishSubject with no replay
        extraBufferCapacity = 1, // Buffer size to allow the latest value to be emitted immediately
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )


    private val CHANNEL_ID = "ForegroundServiceChannel"

    companion object {
        // SGX-010: Replace deprecated ActivityManager.getRunningServices() with a simple AtomicBoolean flag
        private val running = java.util.concurrent.atomic.AtomicBoolean(false)

        var mediaProjectionApiPermissions = false

        fun isRunning(): Boolean = running.get()

        fun isAccessibilityServiceEnabled(
            context: Context,
        ): Boolean {
            val serviceName = GestureDispatchService::class.java
            val am = context.getSystemService(ACCESSIBILITY_SERVICE) as AccessibilityManager
            val enabledServices =
                am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            for (enabledService in enabledServices) {
                val enabledServiceInfo = enabledService.resolveInfo.serviceInfo
                if (enabledServiceInfo.packageName.equals(context.packageName) && enabledServiceInfo.name == serviceName.name) return true
            }
            return false
        }
    }

    private val asyncScope = CoroutineScope(IO + Job())


    override fun onCreate() {
        super.onCreate()
        running.set(true)
        startForegroundService()

        mqttMessageManager = MqttMessageManager(this)
        playerInformation = PlayerInformation(this)
        resourceUsageCollector = ResourceUsageCollector(this)

        screenCaptureManager = ScreenCaptureManager(this)
        createSession()
    }

    val accountReceiver = object : AccountRemovedBroadcaster.AccountReceiver {
        override fun onAccountRemoved() {
            Log.d(TAG, "onAccountRemoved !!!!")
            // Handle account removed
        }
    }


    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val topic = mPref.getString(PREF_DEVICE_CODE)
        Log.d(TAG, "Topic is: $topic")

        // SGX-026: Guard against starting timers before the player code is available.
        // The race condition: createSession() is async — if it hasn't returned yet,
        // topic will be "" (empty string default), causing IllegalArgumentException every 5 min.
        // Timers are started in subscribeToPlayerCodeTopic() after session is confirmed.
        if (!topic.isNullOrEmpty()) {
            // SGX-032: Interval is in milliseconds — 10_000 = 10 seconds. Was "10" (10ms), causing
            // the log queue to be polled 100x/sec, draining logs before they could accumulate.
            startLogSendingTimerCoroutine(topic, 30_000L)
            startSendingResourceUsagePeriodically(topic)
        } else {
            Log.w(TAG, "Device code not yet available — periodic tasks will start after session is established")
        }

        intent?.let {
            if (it.hasExtra("data") && it.hasExtra("result_code")) {
                if (!it.hasExtra("just_start")) {
                    Log.d(TAG, "data received")
                    result_code = it.getIntExtra("result_code", -1)
                    data = intent.getParcelableExtra("data")!!
                }
            }
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        running.set(false)
        try {
            stopLogSendingTimerCoroutine()
            mediaProjectionApi?.stop()
        } catch (e: Exception) {
            Log.i(TAG, "Error stopping log sending timer: ${e.message}", e)
        }
        try {
            resourceUsageCollector?.cleanup()
        } catch (e: Exception) {
            Log.i(TAG, "Error cleaning up resource collector: ${e.message}", e)
        }
    }

    // SGX-015: Remove the recursive self-start that caused MqttClientService to start itself again.
    // Only create the notification channel and call startForeground().
    private fun startForegroundService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "SignageX.AI", IMPORTANCE_DEFAULT
            ).apply {
                description = "Notification channel for SignageX"
            }
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .createNotificationChannel(channel)
        }

        val notification = Builder(this, CHANNEL_ID).setContentTitle("SignageX Service")
            .setContentText("SignageX is running in the foreground").setSmallIcon(R.drawable.logo)
            .build()

        startForeground(1, notification)
    }

    private fun createMqttConnection(topic: String) {
        mqttClientHelper.connect(onConnected = {
            Log.i(TAG, "mqtt connection build successfully.")
            logManager.addLog("player_logs", "MQTT connected to broker", com.signagex.ai.utils.LogLevel.INFO, "")
            subscribeToPlayerCodeTopic(topic)
        }, onConnectionLost = { cause ->
            Log.i(TAG, "Connection lost: $cause")
            logManager.addLog("player_logs", "MQTT connection lost: $cause", com.signagex.ai.utils.LogLevel.ERROR, "")
        }, onMessageReceived = { topic_, message ->
            Log.i(TAG, "onMessageReceived: topic = $topic, message = $message")
            parseMessage(message)
        }, topic)
    }

    private fun parseMessage(message: String) {
        try {
            val jsonObject = JSONObject(message)
            if (jsonObject.has("action")) handleInstantActions(jsonObject)
            mqttMessageManager.parse(message)
        } catch (e: Exception) {
            Log.e(TAG, "parseMessage: ", e)
        }
    }

    private fun handleInstantActions(jsonObject: JSONObject) {
        val actionType = mqttMessageManager.handleActions(jsonObject)

        when (actionType) {
            is MqttMessageManager.MqttInstantAction.NoActionRequired -> {}
            is MqttMessageManager.MqttInstantAction.StartRemoteView -> startRemoveView()
            is MqttMessageManager.MqttInstantAction.StopRemoteView -> stopRemoteView()
            is MqttMessageManager.MqttInstantAction.DeletePlayer -> deletePlayer()
        }
    }

    private fun stopRemoteView() {
        asyncScope.launch {
            val status = RootUtil.requestRoot()
            if (status) screenCaptureManager.stop()
            else withContext(Dispatchers.Main) { mediaProjectionApi?.stop() }
        }
    }

    private fun subscribeToPlayerCodeTopic(topic: String) {
        mPref.putString(PREF_DEVICE_CODE, topic)
        mqttClientHelper.subscribe(topic, onSuccess = {
            publishPlayerInformation(topic)
            // SGX-026: Start periodic tasks HERE — only after we have a confirmed valid player code.
            // This is the guaranteed post-session-creation point, avoiding the race with onStartCommand().
            startLogSendingTimerCoroutine(topic, 10_000L)
            startSendingResourceUsagePeriodically(topic)
        }, onFailed = {
            Log.d(TAG, "Failed to subscribe to topic: $topic")
        })
    }

    private fun publishPlayerInformation(topic: String) {
        val playerInfoJson = playerInformation.collectPlayerInformation()
        Log.i(TAG, "publishPlayerInformation: $playerInfoJson")
        mqttClientHelper.publish(topic, playerInfoJson.toString(), onSuccess = {
            Log.i(TAG, "Successfully published player information to topic: $topic")
        }, onFailed = {
            Log.d(TAG, "Failed to publish player information to topic: $topic")
        })
    }

    private fun startRemoveView() {
        if (Utils.isFireTVDevice(this)){
            Log.w(TAG, "fireStick does not support remoteView....!!")
            return
        }

        asyncScope.launch {
            val status = RootUtil.requestRoot()
            if (status) {
                screenCaptureManager.start(1000)
                screenCaptureManager.setOnScreenshotCapturedListener(object :
                    ScreenCaptureManager.IScreenshotListener {
                    override fun onCaptured(base64: String) {
                        val topic = mPref.getString(PREF_DEVICE_CODE)
                        topic?.let { mqttClientHelper.publishScreenshot(topic, base64) }
                    }
                })
            } else {
                try {
                    Handler(Looper.getMainLooper()).post { startMediaProjection() }
                } catch (e: Exception) {
                    Log.e(TAG, "startRemoveView: ", e)
                }
            }
        }

    }

    private fun startMediaProjection() {
        mediaProjectionApiPermissions = true

        mediaProjectionApi = MediaProjectionApi(this, data, result_code)
        mediaProjectionApi?.start()

        mediaProjectionApi?.setNewScreenListener(this)

        asyncScope.launch {
            getBitmapFlow().collect { bitmap ->
                Log.i(TAG, "bitmap received --- $bitmap")
                val topic = mPref.getString(PREF_DEVICE_CODE)
                val base64 = screenCaptureManager.convertBitmapToBase64(bitmap, 2)
                base64?.let { image ->
                    topic?.let { mqttClientHelper.publishScreenshot(topic, image) }
                }
            }
        }
    }

    private fun getBitmapFlow(): Flow<Bitmap> {
        var lastBitmap: Bitmap? = null

        return messagePublisher
            .sample(2 * 1000)
            .filter { bitmap ->
                if (lastBitmap == null || !bitmap.sameAs(lastBitmap)) {
                    lastBitmap =
                        bitmap.copy(bitmap.config!!, false) // Update lastBitmap with a copy
                    true
                } else {
                    false
                }
            }
            .onEach { bitmap ->
//                bitmap.recycle() // Recycle the bitmap after it's used
            }.flowOn(IO) // Perform flow operations on the IO dispatcher
    }


    private fun clearAppCache() {
        try {
            val dir = application.cacheDir
            dir?.deleteRecursively()
            Log.d(TAG, "App cache cleared")
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }


    private fun deletePlayer() {
        val topic = mPref.getString(PREF_DEVICE_CODE) ?: return
        mPref.putString(PREF_DEVICE_PLAYLIST, "")

        sendBroadCastDeletePlayer()

        mqttClientHelper.unsubscribe(topic, onSuccess = {
            mqttClientHelper.disconnect(onDisconnected = {
                Log.i(TAG, "client disconnected successfully")
                createSession()
            }, onFailed = {
                Log.i(TAG, "failed to disconnect client")
            })
        }, onFailed = {
            Log.i(TAG, "failed to unsubscribe")
        })
    }

    private var resourceUsageJob: Job? = null

    private fun startLogSendingTimerCoroutine(topic: String, interval: Long = 5000L) {
        // SGX-027: Guard against duplicate timers — cancel existing before starting new.
        if (logSendingJob?.isActive == true) {
            Log.d(TAG, "Log sending timer already running, skipping duplicate start")
            return
        }
        logSendingJob?.cancel()
        logSendingJob = CoroutineScope(IO).launch {
            while (isActive) {
                sendPendingLogsToMqtt(topic)
                delay(interval)
            }
        }
    }

    private fun stopLogSendingTimerCoroutine() {
        logSendingJob?.cancel()
        logSendingJob = null
    }

    private fun sendPendingLogsToMqtt(topic: String) {
        val logs = logManager.retrieveLogs()
        if (logs.isNotEmpty()) logs.forEach { log -> sendLogToMqtt(topic, log) }
    }


    private fun startSendingResourceUsagePeriodically(topic: String) {
        // SGX-027: Guard against duplicate timers on repeated onStartCommand() calls.
        if (resourceUsageJob?.isActive == true) {
            Log.d(TAG, "Resource usage timer already running, skipping duplicate start")
            return
        }
        resourceUsageJob?.cancel()
        resourceUsageJob = asyncScope.launch {
            try {
                while (isActive) {
                    try {
                        if (mqttClientHelper.isConnected()) sendResourceUsageToMqtt(topic)
                        Log.i(TAG, "Resources send successfully to $topic")
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in resource usage collection cycle: ${e.message}", e)
                    }
                    delay(5 * 60 * 1000L)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Fatal error in resource usage periodic task: ${e.message}", e)
            }
        }
    }

    private fun sendResourceUsageToMqtt(topic: String) {
        sendResourceUsage(
            topic = topic,
            context = application, // ensure `context` is accessible here
        )
    }

    fun sendResourceUsage(
        topic: String, context: Context,
    ) {
        try {
            val resourceUsageJson = try {
                resourceUsageCollector?.collectUsageJson(application, mqttClientHelper)
            } catch (e: Exception) {
                Log.e(TAG, "Error collecting resource usage data: ${e.message}", e)
                return
            }

            try {
                resourceUsageJson?.let { mqttClientHelper.publish(topic, resourceUsageJson) }
                Log.d(TAG, "Resource usage sent to MQTT successfully")
            } catch (e: MqttException) {
                Log.e(TAG, "MQTT exception while publishing resource usage", e)
            } catch (e: Exception) {
                Log.e(TAG, "Error publishing resource usage to MQTT: ${e.message}", e)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in sendResourceUsage: ${e.message}", e)
        }
    }


    private fun sendLogToMqtt(topic: String, log: LogEntry) {
        val logJson = """{
        "action": "${log.action}",
        "log": "${log.log}",
        "name": "${log.name}",
        "type": "${log.type}",
        "date_time": "${log.date_time}",
        "sender": "android"
    }""".trimIndent()

        try {
            mqttClientHelper.publish(topic, logJson)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to publish log to MQTT", e)
        }
    }

    private fun createRequestBody(): RequestBody {
        val jsonArray = PlayerInformation(this).getListOfMacAddresses()
        val jsonString = jsonArray.toString()

        Log.i(TAG, "mac-address: $jsonString")
        Log.d("JSON", jsonArray.toString())

        return RequestBody.create(
            "application/json; charset=utf-8".toMediaType(), jsonString
        )
    }

    private suspend fun sendPlayerInformationRequest(requestBody: RequestBody): Response<PlayerModel>? {
        return withContext(IO) {
            try {
                if (isInternetAvailable(application)) {
                    Repository.apiService.sendPlayerInformation(requestBody).execute()
                } else {
                    Log.e(TAG, "No internet connection")
                    null
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error sending request: ${e.message}")
                null
            }
        }
    }

    private fun createSession() {
        asyncScope.launch {
            var retries = 0
            val maxRetries = 5
            while (retries < maxRetries) {
                val requestBody = createRequestBody()
                val result = withContext(IO) { sendPlayerInformationRequest(requestBody) }

                result?.body()?.let {
                    mPref.putString(PREF_DEVICE_DETAILS, Gson().toJson(it))
                    sendBroadCast()
                    it.player_code.let { code -> createMqttConnection(code) }
                    Log.i(TAG, "API response received ...! ${result.raw().message}")
                    Log.d(TAG, "postPlayerConnection Api response ${result.body()}")
                    return@launch  // Success — exit retry loop
                }

                Log.d(TAG, "postPlayerConnection Api response ${result?.body()}")
                retries++
                if (retries < maxRetries) {
                    val delayMs = minOf(5000L * (1L shl (retries - 1)), 30000L)
                    Log.w(TAG, "createSession failed, retrying ($retries/$maxRetries) in ${delayMs / 1000}s")
                    delay(delayMs)
                }
            }
            Log.e(TAG, "createSession: exhausted all $maxRetries retries")
        }
    }

    private fun sendBroadCast() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    private fun sendBroadCastDeletePlayer() {
        val intent = Intent(MQTT_MESSAGE_RECEIVED_DELETE_PLAYER)
        LocalBroadcastManager.getInstance(this).sendBroadcast(intent)
    }

    override fun onAccountRemoved() {
        Log.d(TAG, "onAccountRemoved !!!!")
    }

    override fun onScreenCaptured(bitmap: Bitmap?) {
        bitmap?.let { messagePublisher.tryEmit(bitmap) }

    }

}









