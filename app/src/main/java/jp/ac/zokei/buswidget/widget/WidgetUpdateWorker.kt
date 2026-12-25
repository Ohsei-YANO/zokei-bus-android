package jp.ac.zokei.buswidget.widget

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import jp.ac.zokei.buswidget.data.LocationDirectionResolver
import jp.ac.zokei.buswidget.data.WidgetDisplayMode
import jp.ac.zokei.buswidget.data.WidgetRepository
import java.util.concurrent.TimeUnit

class WidgetUpdateWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (WidgetRepository.getDisplayMode(applicationContext) == WidgetDisplayMode.AUTO_LOCATION_TWO_BUSES) {
            WidgetRepository.setManualDirectionOverride(applicationContext, null)
            LocationDirectionResolver.resolveAndSave(applicationContext)
        }
        val fetchResult = WidgetRepository.fetchAndCache(applicationContext)
        ZokeiBusWidgetProvider.updateAllWidgets(applicationContext, isRefreshing = false)
        return if (fetchResult.isSuccess) {
            Result.success()
        } else {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val PERIODIC_WORK_NAME = "zokei_bus_widget_periodic_refresh"
        private const val IMMEDIATE_WORK_NAME = "zokei_bus_widget_immediate_refresh"

        fun schedulePeriodic(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<WidgetUpdateWorker>(
                15, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueImmediate(context: Context) {
            val request = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }

        fun cancelPeriodic(context: Context) {
            WorkManager.getInstance(context.applicationContext)
                .cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }
}
