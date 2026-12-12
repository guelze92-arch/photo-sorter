package com.photosorter.app

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast

/** 삼성 갤러리(또는 기본 사진 앱)로 연결 */
object Gallery {
    private const val SAMSUNG = "com.sec.android.gallery3d"

    fun isVideo(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in setOf("mp4", "mov", "3gp", "mkv", "webm", "m4v")

    @Suppress("DEPRECATION")
    fun uriOf(ctx: Context, path: String): Uri? = try {
        val base = if (isVideo(path)) MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        else MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        ctx.contentResolver.query(
            base, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DATA}=?", arrayOf(path), null,
        )?.use { c ->
            if (c.moveToFirst()) ContentUris.withAppendedId(base, c.getLong(0)) else null
        }
    } catch (e: Exception) {
        null
    }

    /** 사진 한 장을 갤러리로 연다 */
    fun open(ctx: Context, path: String) {
        val uri = uriOf(ctx, path)
        if (uri == null) {
            Toast.makeText(ctx, "갤러리가 아직 이 사진을 못 찾았어요. 잠시 뒤 다시 눌러주세요.", Toast.LENGTH_SHORT).show()
            return
        }
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (isVideo(path)) "video/*" else "image/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }
    }

    /** 갤러리 앱 열기 (앨범 탭은 갤러리에서 선택) */
    fun openApp(ctx: Context) {
        val i = ctx.packageManager.getLaunchIntentForPackage(SAMSUNG)
            ?: Intent(Intent.ACTION_VIEW).setType("image/*")
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(i) }.onFailure {
            Toast.makeText(ctx, "갤러리 앱을 열 수 없어요", Toast.LENGTH_SHORT).show()
        }
    }
}
