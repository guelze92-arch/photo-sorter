package com.photosorter.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.view.View
import android.widget.RemoteViews
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/** 홈 화면 위젯 '오늘의 추억': 하이라이트 사진·영상을 하루 1장씩 보여준다. */
class HighlightWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        // 앱(App.onCreate)이 먼저 떠서 저장소는 이미 준비돼 있다
        val pending = goAsync()
        Thread {
            try {
                WidgetUpdater.render(ctx, force = false)
            } finally {
                pending.finish()
            }
        }.start()
    }
}

object WidgetUpdater {
    private const val SHOWN_GAP_DAYS = 30

    fun hasWidgets(ctx: Context): Boolean =
        AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, HighlightWidget::class.java)).isNotEmpty()

    /** 날짜가 바뀌었으면 새 사진으로 (SortWorker 가 15분마다 부른다) */
    fun refreshIfNewDay(ctx: Context) {
        if (!hasWidgets(ctx)) return
        if (Prefs.widgetDay == Highlights.today() && File(Prefs.widgetPath).exists()) return
        render(ctx, force = false)
    }

    /** 고를 수 있는 사진: 확정한 하이라이트 전부. 없으면 최근 하트, 그것도 없으면 최근 석 달 자동 후보. */
    private fun pool(): List<String> {
        val chosen = Highlights.allPicks().values.flatten().distinct().filter { File(it).exists() }
        if (chosen.isNotEmpty()) return chosen
        // 아직 확정 전이면 하트 누른 사진, 그것도 없으면 최근 석 달 자동 후보
        val liked = Pick.months().take(3).flatMap { Pick.likes(it) }.filter { File(it).exists() }
        if (liked.isNotEmpty()) return liked
        return Highlights.months().take(3).flatMap { mk -> Highlights.monthCandidates(mk, Highlights.PICK).map { it.s.path } }
    }

    private fun takenOf(path: String): Long =
        Catalog.get(path)?.taken ?: Highlights.scores(Highlights.monthKey(File(path).lastModified())).firstOrNull { it.path == path }?.taken
            ?: File(path).lastModified()

    /** 오늘의 1장: ① 몇 년 전 이번 주(앞뒤 3일) ② 30일 안에 안 본 것 ③ 아무거나. 날짜로 정해서 하루 동안 같다. */
    fun pick(): String? {
        val list = pool()
        if (list.isEmpty()) return null
        val today = Highlights.today()
        val now = Calendar.getInstance()
        val shown = Highlights.shownDays()
        fun fresh(p: String) = (shown[p] ?: Long.MIN_VALUE / 2) < today - SHOWN_GAP_DAYS
        val past = list.filter { p ->
            val c = Calendar.getInstance().apply { timeInMillis = takenOf(p) }
            c.get(Calendar.YEAR) < now.get(Calendar.YEAR) &&
                abs(c.get(Calendar.DAY_OF_YEAR) - now.get(Calendar.DAY_OF_YEAR)) <= 3
        }.filter(::fresh)
        val unseen = list.filter(::fresh)
        val from = past.ifEmpty { unseen.ifEmpty { list } }
        // 순위(Elo)가 높은 사진부터, 같은 점수면 날짜로 섞기
        val r = Pick.ratings(from)
        val top = from.sortedByDescending { r[it]!!.first }.take(5)
        val idx = ((today * 2654435761L) % top.size).toInt().let { if (it < 0) it + top.size else it }
        return top[idx]
    }

    fun caption(path: String): String {
        val taken = takenOf(path)
        val d = Date(taken)
        val now = Calendar.getInstance()
        val c = Calendar.getInstance().apply { timeInMillis = taken }
        val years = now.get(Calendar.YEAR) - c.get(Calendar.YEAR)
        val parts = mutableListOf<String>()
        parts += if (years >= 1 && abs(c.get(Calendar.DAY_OF_YEAR) - now.get(Calendar.DAY_OF_YEAR)) <= 3) "${years}년 전 이번 주"
        else SimpleDateFormat("yyyy년 M월 d일", Locale.KOREA).format(d)
        val ev = Catalog.get(path)?.event ?: ""
        if (ev.isNotEmpty()) Catalog.events().firstOrNull { it.id == ev }?.name?.let { parts += it.replace('_', ' ') }
        Pick.babyAge(taken)?.let { parts += it }
        return parts.joinToString(" · ")
    }

    private fun thumb(path: String): Bitmap? {
        if (!Gallery.isVideo(path)) return Classifier.loadBitmap(path, maxSide = 720)
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val fm = Highlights.scores(Highlights.monthKey(takenOf(path))).firstOrNull { it.path == path }?.frameMs ?: 0L
            mmr.getScaledFrameAtTime(fm * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 720, 720)
        } catch (e: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    /** 위젯을 그린다. force=true 면 오늘 사진을 다시 고른다(다음 사진). */
    fun render(ctx: Context, force: Boolean) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, HighlightWidget::class.java))
        if (ids.isEmpty()) return
        val today = Highlights.today()
        var path = Prefs.widgetPath
        if (force || Prefs.widgetDay != today || !File(path).exists()) {
            if (force && path.isNotEmpty()) Highlights.markShown(path, today)
            path = pick() ?: ""
            Prefs.widgetPath = path
            Prefs.widgetDay = today
            if (path.isNotEmpty()) Highlights.markShown(path, today)
        }
        val rv = RemoteViews(ctx.packageName, R.layout.widget_highlight)
        val openApp = PendingIntent.getActivity(
            ctx, 7001, Intent(ctx, MainActivity::class.java).putExtra("tab", "HIGHLIGHT")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        if (path.isEmpty()) {
            rv.setImageViewResource(R.id.w_image, R.drawable.ic_launcher)
            rv.setTextViewText(R.id.w_caption, "하이라이트가 생기면 여기에 하루 1장씩 보여드려요")
            rv.setViewVisibility(R.id.w_play, View.GONE)
            rv.setOnClickPendingIntent(R.id.w_root, openApp)
        } else {
            val bmp = thumb(path)
            if (bmp != null) rv.setImageViewBitmap(R.id.w_image, bmp) else rv.setImageViewResource(R.id.w_image, R.drawable.ic_launcher)
            rv.setTextViewText(R.id.w_caption, caption(path))
            rv.setViewVisibility(R.id.w_play, if (Gallery.isVideo(path)) View.VISIBLE else View.GONE)
            val uri = Gallery.uriOf(ctx, path)
            val tap = if (uri != null) {
                PendingIntent.getActivity(
                    ctx, 7002,
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (Gallery.isVideo(path)) "video/*" else "image/*")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else openApp
            rv.setOnClickPendingIntent(R.id.w_root, tap)
        }
        mgr.updateAppWidget(ids, rv)
    }
}
