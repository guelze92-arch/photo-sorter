package com.photosorter.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 전체 사진 분석·적용을 '진행 중' 알림과 함께 돌린다.
 * 앱을 닫거나 화면을 꺼도 계속되고, 진행 상황은 알림과 사건 탭에 보인다.
 */
class AnalysisWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val mode = inputData.getString(KEY_MODE) ?: MODE_ANALYZE
        createChannel(applicationContext)
        runCatching { setForeground(info("준비 중…")) }
        // 진행 문구를 알림에 반영
        val ticker = CoroutineScope(Dispatchers.Default).launch {
            var last = ""
            while (true) {
                val p = Events.progress.value
                if (p != last && p.isNotEmpty()) {
                    last = p
                    runCatching { setForeground(info(p)) }
                }
                delay(3000)
            }
        }
        try {
            if (mode == MODE_APPLY) {
                Events.applyCurrent(applicationContext)
            } else {
                Events.analyze(applicationContext, Prefs.analysisAll, Prefs.analysisClassify)
            }
        } finally {
            ticker.cancel()
        }
        done(if (mode == MODE_APPLY) "정리 완료" else "분석 완료 · 미리보기를 확인하세요", Events.progress.value)
        return Result.success()
    }

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        applicationContext, 7,
        Intent(applicationContext, MainActivity::class.java).putExtra("tab", "EVENTS"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun info(text: String): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("사진 정리반 · 사진 분석 중")
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openApp())
            .build()
        return ForegroundInfo(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun done(title: String, text: String) {
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(applicationContext).notify(NOTI_ID + 1, n)
        } catch (e: SecurityException) {
            // 알림 권한 없음
        }
    }

    companion object {
        const val KEY_MODE = "mode"
        const val MODE_ANALYZE = "analyze"
        const val MODE_APPLY = "apply"
        private const val CHANNEL = "analysis"
        private const val NOTI_ID = 4200

        fun createChannel(ctx: Context) {
            val ch = NotificationChannel(CHANNEL, "사진 분석 진행", NotificationManager.IMPORTANCE_LOW)
            ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
        }

        fun enqueue(ctx: Context, mode: String) {
            val req = OneTimeWorkRequestBuilder<AnalysisWorker>()
                .setInputData(workDataOf(KEY_MODE to mode))
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("photo-analysis", ExistingWorkPolicy.KEEP, req)
        }
    }
}
