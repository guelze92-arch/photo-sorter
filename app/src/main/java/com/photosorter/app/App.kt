package com.photosorter.app

import android.Manifest
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class App : Application(), ImageLoaderFactory {
    // 동영상 썸네일도 보이도록
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .build()

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        Store.init(this)
        Albums.init(this)
        Catalog.init(this)
        Blog.init(this)
        Highlights.init(this)
        Notifier.createChannel(this)
        schedule(this)
    }

    companion object {
        private const val WORK = "auto-sort"
        private const val HL_WORK = "highlight-score"

        fun schedule(ctx: Context) {
            val wm = WorkManager.getInstance(ctx)
            // 하이라이트 점수: 하루 1번, 충전 중이고 배터리가 넉넉할 때만
            val hl = PeriodicWorkRequestBuilder<HighlightWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .build()
            wm.enqueueUniquePeriodicWork(HL_WORK, ExistingPeriodicWorkPolicy.KEEP, hl)
            if (Prefs.autoEnabled) {
                val req = PeriodicWorkRequestBuilder<SortWorker>(15, TimeUnit.MINUTES).build()
                wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, req)
            } else {
                wm.cancelUniqueWork(WORK)
            }
        }
    }
}

/** 15분마다 깨어나 새 사진을 정리한다. */
class SortWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        try {
            Scanner.run(applicationContext)
            Notifier.maybeDailySummary(applicationContext)
        } catch (e: Exception) {
            // 다음 주기에 다시 시도
        }
        runCatching { Highlights.maybeNotifyMonth(applicationContext) }
        runCatching { WidgetUpdater.refreshIfNewDay(applicationContext) }
        return Result.success()
    }
}

/** 충전 중에 하루 1번: 점수 없는 추억 사진·영상에 하이라이트 점수를 매긴다 (한 번에 최대 800장, 남은 건 다음 날). */
class HighlightWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        runCatching { Highlights.scoreMissing(applicationContext, 800) }
        runCatching { Taste.embedMissing(applicationContext, 1500) }
        runCatching { Highlights.maybeNotifyMonth(applicationContext) }
        runCatching { WidgetUpdater.refreshIfNewDay(applicationContext) }
        return Result.success()
    }
}

object Notifier {
    /** 단순 알림 */
    fun simple(ctx: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(title.hashCode(), n)
        } catch (e: SecurityException) {
            // 알림 권한 없음
        }
    }

    /** 여행·기념일 앨범이 자동으로 만들어졌을 때 (이름 바꾸기·되돌리기는 앱 '사건' 탭) */
    fun event(ctx: Context, ev: PlannedEvent) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val open = PendingIntent.getActivity(
            ctx, ev.id.hashCode(), Intent(ctx, MainActivity::class.java).putExtra("tab", "EVENTS"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val kind = if (ev.type == Target.TRIP) "여행" else ev.type.label
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("$kind 앨범을 만들었어요")
            .setContentText("${ev.name} · ${ev.paths.size}장 · 눌러서 이름 바꾸기/되돌리기")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(ev.id.hashCode(), n)
        } catch (e: SecurityException) {
            // 알림 권한 없음
        }
    }

    /** 누르면 앱의 탭을 여는 알림 */
    fun open(ctx: Context, title: String, text: String, tab: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val pi = PendingIntent.getActivity(
            ctx, tab.hashCode(), Intent(ctx, MainActivity::class.java).putExtra("tab", tab),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(title.hashCode(), n)
        } catch (e: SecurityException) {
            // 알림 권한 없음
        }
    }

    private const val CHANNEL = "summary"

    fun createChannel(ctx: Context) {
        val ch = NotificationChannel(CHANNEL, "하루 요약", NotificationManager.IMPORTANCE_LOW)
        ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(ch)
    }

    /** 밤 9시 이후 하루 1번 요약 알림 */
    fun maybeDailySummary(ctx: Context) {
        if (!Prefs.notify) return
        if (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) < 21) return
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.KOREA).format(Date())
        if (Prefs.lastSummaryDay == day) return
        Prefs.lastSummaryDay = day

        val t = Store.today()
        if (t.person + t.doc + t.review + t.daily == 0) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return

        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val text = "인물 ${t.person}장 · 일상 ${t.daily}장 · 보관 ${t.doc}장" + (if (t.medical > 0) "(의료 ${t.medical}장)" else "") + " 정리" +
            if (t.review > 0) " · 검토 대기 ${t.review}장" else ""
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle("오늘의 사진 정리")
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(1, n)
        } catch (e: SecurityException) {
            // 알림 권한 없음
        }
    }
}
