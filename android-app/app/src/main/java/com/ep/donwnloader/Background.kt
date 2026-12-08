package com.ep.donwnloader

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** App 完全退出后，仍按周期（≥15 分钟）复测代理并记录最优——「持续优化」的后台部分。 */
class OptimizeWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        Store.init(applicationContext, startServices = false)
        // 外部目录周期监控（Bug1 修复）：属主 App（Edqiu）新下载的文件后台增量入库。
        // 独立于代理优选开关——登记素材不应取决于「自动优选」是否打开。
        withContext(Dispatchers.IO) { Store.tasks.autoSyncExternal { !isActive } }
        currentCoroutineContext().ensureActive()
        if (!Store.prefs.autoOptimize) return Result.success()
        if (Store.proxy.testing.value) return Result.success()
        // 移动数据下后台只测延迟不跑吞吐，避免后台流量激增
        withContext(Dispatchers.IO) { Store.proxy.detectAndTest("后台优选", testThroughput = !Store.proxy.meteredNetwork()) }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            try {
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                    "proxy_optimize", ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<OptimizeWorker>(15, TimeUnit.MINUTES).build())
            } catch (_: Exception) { /* WorkManager 不可用时静默降级为应用内优选 */ }
        }
    }
}

/** TaskManager 在有任务入队/重试时调起前台服务。 */
fun ensureDownloadService(ctx: Context) {
    try {
        ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java))
    } catch (_: Exception) { /* 通知权限受限时不影响应用内下载 */ }
}
