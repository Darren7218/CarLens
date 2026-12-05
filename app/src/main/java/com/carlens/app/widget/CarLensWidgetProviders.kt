package com.carlens.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.carlens.ui.components.WidgetSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

abstract class BaseCarLensWidgetProvider(
    @Suppress("unused") private val defaultSize: WidgetSize,
) : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        triggerAsyncUpdate(context)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        triggerAsyncUpdate(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == CarLensWidgetManager.ACTION_REFRESH_WIDGETS) {
            triggerAsyncUpdate(context)
        }
    }

    private fun triggerAsyncUpdate(context: Context) {
        val pending = goAsync()
        val appContext = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                CarLensWidgetManager.updateAllWidgets(appContext)
            } finally {
                pending.finish()
            }
        }
    }
}

class CarLensCompactWidgetProvider : BaseCarLensWidgetProvider(WidgetSize.COMPACT)

class CarLensMediumWidgetProvider : BaseCarLensWidgetProvider(WidgetSize.MEDIUM)

class CarLensLargeWidgetProvider : BaseCarLensWidgetProvider(WidgetSize.LARGE)
