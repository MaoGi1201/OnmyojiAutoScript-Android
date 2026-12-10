// SPDX-License-Identifier: AGPL-3.0-only
// Hosts the pairing notification as a foreground service.
//
// Why a service instead of a plain notification: foreground-service notifications render their
// action buttons even while collapsed, whereas a normal notification hides them behind the
// expand chevron. On ColorOS tapping that chevron dismisses the system pairing dialog, which
// also stops adbd's pairing service — so the code must be typed without ever expanding.
// This mirrors Shizuku's AdbPairingService.
package com.oas.android.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.oas.android.OasApp
import com.oas.android.R
import com.oas.android.adb.AdbKey
import com.oas.android.adb.MdnsProbe
import com.oas.android.adb.PairingConnection

class PairingService : Service() {

    companion object {
        private const val CHANNEL_ID = "oas_pairing"
        private const val NOTIFICATION_ID = 1001
        const val KEY_CODE = "pairing_code"
        private const val KEY_PORT = "pairing_port"
        private const val ACTION_START = "com.oas.android.PAIR_START"
        private const val ACTION_CODE = "com.oas.android.PAIR_CODE"
        /**
         * Pairs straight from intent extras, skipping the notification RemoteInput.
         *
         * Some ROMs (ColorOS 14/15 in particular) do not surface this foreground notification at
         * all, so the shade-driven path leaves users with no way to enter the code. This entry
         * point keeps pairing scriptable and is what `adb shell am start-foreground-service`
         * uses in diagnostics.
         */
        private const val ACTION_CODE_DIRECT = "com.oas.android.PAIR_CODE_DIRECT"

        @JvmStatic
        fun start(context: Context) {
            val intent = Intent(context, PairingService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        /** Called by [PairingCodeReceiver] once the user submitted the code. */
        @JvmStatic
        fun submit(context: Context, code: String) {
            val intent = Intent(context, PairingService::class.java)
                .setAction(ACTION_CODE)
                .putExtra(KEY_CODE, code)
            context.startForegroundService(intent)
        }

        /** Last discovered pairing port, kept across service restarts. */
        @Volatile
        var lastPort: Int = -1
    }

    private var port = -1
    private var searching = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "配对码连接", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                setShowBadge(false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setAllowBubbles(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                post(searchingNotification())
                startDiscovery()
            }
            ACTION_CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)?.toString()?.trim().orEmpty()
                // A second startForeground() on an already-foreground service can throw; if it
                // did, the pairing thread below would never be reached and the notification
                // would stay frozen on "service found". Swallow it and pair anyway.
                runCatching { post(workingNotification()) }
                Thread { pair(code, lastPort) }.start()
            }
            ACTION_CODE_DIRECT -> {
                val code = intent.getStringExtra(KEY_CODE)?.trim().orEmpty()
                val target = intent.getIntExtra(KEY_PORT, lastPort)
                runCatching { post(workingNotification()) }
                Thread { pair(code, target) }.start()
            }
            else -> return START_NOT_STICKY
        }
        return START_REDELIVER_INTENT
    }

    private fun post(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    /** Re-scans until adbd's pairing service appears, which only happens when the dialog opens. */
    private fun startDiscovery() {
        if (searching) return
        searching = true
        Thread {
            val probe = MdnsProbe(this)
            repeat(24) {
                val endpoint = probe.find("_adb-tls-pairing._tcp", 8000)
                if (endpoint != null) {
                    port = endpoint.port
                    lastPort = endpoint.port
                    post(inputNotification(endpoint.port))
                    return@Thread
                }
            }
            searching = false
            post(statusNotification(
                "未找到配对服务",
                "请确认已在设置中打开「使用配对码配对设备」后重试"
            ))
        }.start()
    }

    private fun pair(code: String, target: Int) {
        val app = application as OasApp
        if (code.length != 6 || target <= 0) {
            finish(statusNotification("配对失败", "配对码格式不正确，请重新打开配对码后重试"))
            return
        }
        try {
            // Pair over loopback: this app runs on the same device adbd does.
            val failure = PairingConnection(
                "127.0.0.1", target, code, AdbKey(this)
            ).pair(25000)
            if (failure != null) {
                finish(statusNotification("配对失败", failure))
                return
            }
            searching = false
            // Do NOT auto-connect here: mDNS may still hold the discovery listener and an
            // immediate lookup fails with "listener already in use". The user returns to the
            // panel and taps 授权并连接, which leaves plenty of gap.
            finish(statusNotification("配对成功", "请返回 OASA 应用，点「授权并连接」完成激活"))
        } catch (error: Throwable) {
            finish(statusNotification("配对失败", error.message ?: error.javaClass.simpleName))
        }
    }

    private fun finish(notification: Notification) {
        // Leaving the service foregrounded would pin the "正在配对" notification forever, and a
        // second startForeground() on an already-foreground service can throw. Drop the
        // foreground state first, then post the result as a normal notification.
        stopForeground(STOP_FOREGROUND_REMOVE)
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
        stopSelf()
    }

    // ---------------------------------------------------------------- notifications

    private fun base(): NotificationCompat.Builder =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_oasa)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setAutoCancel(false)

    private fun searchingNotification(): Notification =
        base()
            .setContentTitle("正在搜索配对服务")
            .setContentText("请在设置中打开「使用配对码配对设备」")
            .build()

    private fun inputNotification(port: Int): Notification {
        val remote = RemoteInput.Builder(KEY_CODE).setLabel("6 位配对码").build()
        // Matches Shizuku's AdbPairingService: RemoteInput targets the service directly.
        val intent = Intent(this, PairingService::class.java).setAction(ACTION_CODE)
        val pending = PendingIntent.getForegroundService(
            this, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val action = NotificationCompat.Action.Builder(0, "输入配对码", pending)
            .addRemoteInput(remote)
            .build()
        return base()
            .setContentTitle("已找到配对服务")
            .setContentText("点下方「输入配对码」，填入屏幕上显示的 6 位码")
            .addAction(action)
            .build()
    }

    private fun workingNotification(): Notification =
        base()
            .setContentTitle("正在配对")
            .setContentText("正在与设备完成密钥交换…")
            .build()

    private fun statusNotification(title: String, text: String): Notification =
        base()
            .setOngoing(false)
            .setAutoCancel(true)
            .setContentTitle(title)
            .setContentText(text)
            .build()
}
