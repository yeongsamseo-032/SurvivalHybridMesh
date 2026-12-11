package com.survival.hybridmesh

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File

class OfflineApkPropagator(private val context: Context) {

    fun getSelfApkFile(): File? {
        return try {
            val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getApplicationInfo(
                    context.packageName,
                    PackageManager.ApplicationInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getApplicationInfo(context.packageName, 0)
            }

            val apkFile = File(appInfo.sourceDir)
            if (apkFile.exists() && apkFile.canRead()) apkFile else null
        } catch (e: Exception) {
            null
        }
    }

    fun shareApkViaSystemOfflineChannel(shareFileName: String = "SurvivalHybridMesh.apk") {
        val sourceApk = getSelfApkFile() ?: return

        val cacheShareDir = File(context.cacheDir, "offline_share").apply { mkdirs() }
        val tempApkFile = File(cacheShareDir, shareFileName)
        sourceApk.copyTo(tempApkFile, overwrite = true)

        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, tempApkFile)

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.android.package-archive"
            putExtra(Intent.EXTRA_STREAM, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        val chooser = Intent.createChooser(shareIntent, "인터넷 없이 주변 기기로 앱 설치 파일 전송").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }
}