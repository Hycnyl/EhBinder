/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
// Data sync notification adapted from EhViewer-Revived d47ea5ba DownloadService.
package com.hycnyl.ehbinder.engine

import android.app.*
import android.content.*
import android.content.pm.ServiceInfo
import android.os.*
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hycnyl.ehbinder.BinderApp
import com.hycnyl.ehbinder.MainActivity
import com.hycnyl.ehbinder.R
import com.hycnyl.ehbinder.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

class QueueService : Service() {
    private val app get() = application as BinderApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val kick = Channel<Unit>(Channel.CONFLATED)
    private val jobs = mutableMapOf<Lane,Job>()
    private var lastStart = 0
    private var lastUpdate = 0L
    private var lastPhase: Problem? = null
    private var pumping = false

    companion object {
        private const val CHANNEL = "transfers"
        private const val ID = 21
        fun start(context: Context) {
            ContextCompat.startForegroundService(context,Intent(context,QueueService::class.java))
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(ContextCompat.getContextForLanguage(base))
    }

    override fun onBind(intent: Intent?) = null

    private fun notification(task: ArchiveTask?): Notification {
        val pending = PendingIntent.getActivity(this,0,
            Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val process = task?.lane == Lane.PROCESS
        val progress = if (process) task.page.toLong() else task?.bytes ?: 0L
        val total = if (process) task.pages.toLong() else task?.total ?: 0L
        val description = when {
            task == null -> getString(R.string.queue_start)
            process && total > 0 -> getString(R.string.queue_pages,progress,total)
            process -> getString(R.string.queue_work)
            task.problem == Problem.RECONNECTING -> getString(R.string.queue_reconnecting,Formatter.formatShortFileSize(this,task.bytes))
            task.problem == Problem.CHECKING -> getString(R.string.queue_checking)
            task.transfer == Transfer.RUNNING -> {
                fun size(n: Long) = Formatter.formatShortFileSize(this,n)
                size(task.bytes) + (if (total > 0) " / " + size(total) else "") + "  ·  " + size(task.speed) + "/s"
            }
            else -> getString(R.string.queue_query)
        }
        return NotificationCompat.Builder(this,CHANNEL)
            .setSmallIcon(R.drawable.ic_status).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setContentTitle("EhBinder")
            .setContentText(description).setContentIntent(pending)
            .setProgress(100,if (total > 0) (progress*100/total).toInt().coerceIn(0,100) else 0,total<=0)
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL,getString(R.string.queue_channel),NotificationManager.IMPORTANCE_LOW))
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID,notification(null),ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID,notification(null))
        scope.launch {
            app.store.dao.observe().collect { rows ->
                val now = SystemClock.elapsedRealtime()
                val current = rows.firstOrNull { it.lane != Lane.IDLE }
                if (current != null && (now - lastUpdate >= 600 || current.problem != lastPhase)) {
                    lastPhase = current.problem
                    lastUpdate = now
                    nm.notify(ID,notification(current))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        kick.trySend(Unit)
        if (!pumping) {
            pumping = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { app.coordinator.recover() }
                    for (signal in kick) {
                        val observed = lastStart
                        for (lane in listOf(Lane.DOWNLOAD,Lane.PROCESS)) {
                            if (jobs[lane]?.isCompleted == false) continue
                            // A cancellation between claim and the worker's first
                            // instruction must still enter execute()'s release path.
                            withContext(NonCancellable) {
                                val task = app.store.claim(lane) ?: return@withContext
                                val worker = scope.launch(Dispatchers.IO, start=CoroutineStart.UNDISPATCHED) {
                                    app.coordinator.execute(task)
                                }
                                jobs[lane] = worker
                                worker.invokeOnCompletion { kick.trySend(Unit) }
                            }
                        }
                        if (jobs.values.all { it.isCompleted } && observed == lastStart) {
                            // Claim once more after a completion; the other lane may have scheduled work.
                            if (jobs.isNotEmpty() || kick.tryReceive().isSuccess) { jobs.clear(); kick.trySend(Unit); continue }
                            break
                        }
                    }
                } finally {
                    pumping = false
                    stopSelfResult(lastStart)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopSelf()
    }
    override fun onDestroy() {
        scope.cancel()
        kick.close()
        super.onDestroy()
    }
}
