package com.carlens.app.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.carlens.app.MainActivity
import com.carlens.app.R
import com.carlens.domain.calc.CostSummarizer
import com.carlens.domain.calc.CostSummary
import com.carlens.domain.calc.CostView
import com.carlens.domain.calc.DocumentStatus
import com.carlens.domain.calc.DueState
import com.carlens.domain.calc.FuelEconomyCalculator
import com.carlens.domain.calc.FuelEconomyReport
import com.carlens.domain.calc.MaintenanceEvaluator
import com.carlens.domain.calc.MaintenanceStatus
import com.carlens.domain.calc.MileageSnapshot
import com.carlens.domain.calc.Units
import com.carlens.domain.model.AppSettings
import com.carlens.domain.model.Vehicle
import com.carlens.domain.repository.ExpenseRepository
import com.carlens.domain.repository.FuelRepository
import com.carlens.domain.repository.OdometerRepository
import com.carlens.domain.repository.SettingsRepository
import com.carlens.domain.repository.VehicleRepository
import com.carlens.domain.usecase.EvaluateMaintenance
import com.carlens.domain.usecase.EvaluateRenewals
import com.carlens.ui.components.WidgetAction
import com.carlens.ui.components.WidgetSize
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.time.Clock
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun vehicleRepo(): VehicleRepository
    fun odometerRepo(): OdometerRepository
    fun fuelRepo(): FuelRepository
    fun expenseRepo(): ExpenseRepository
    fun settingsRepo(): SettingsRepository
    fun evaluateMaintenance(): EvaluateMaintenance
    fun evaluateRenewals(): EvaluateRenewals
    fun clock(): Clock
}

private data class WidgetDataSnapshot(
    val settings: AppSettings,
    val vehicle: Vehicle?,
    val mileage: MileageSnapshot,
    val fuelEconomy: FuelEconomyReport,
    val monthCost: CostSummary?,
    val nextMaintenance: MaintenanceStatus?,
    val nextRenewal: DocumentStatus?,
)

object CarLensWidgetManager {
    const val ACTION_REFRESH_WIDGETS = "com.carlens.app.action.REFRESH_WIDGETS"
    const val EXTRA_WIDGET_ACTION = "widget_action"
    const val EXTRA_VEHICLE_ID = "vehicle_id"

    private val shortDateFmt: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)

    suspend fun updateAllWidgets(context: Context) {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)
        val providerPairs = listOf(
            CarLensCompactWidgetProvider::class.java to WidgetSize.COMPACT,
            CarLensMediumWidgetProvider::class.java to WidgetSize.MEDIUM,
            CarLensLargeWidgetProvider::class.java to WidgetSize.LARGE,
        )
        val targets = providerPairs.map { (cls, defaultSize) ->
            val ids = manager.getAppWidgetIds(ComponentName(appContext, cls))
            Triple(cls, defaultSize, ids)
        }
        if (targets.all { it.third.isEmpty() }) return

        val snapshot = loadSnapshot(appContext)
        targets.forEach { (_, defaultSize, ids) ->
            ids.forEach { appWidgetId ->
                val options = manager.getAppWidgetOptions(appWidgetId)
                val size = resolveLayoutSize(options, defaultSize)
                val views = buildRemoteViews(appContext, appWidgetId, size, snapshot)
                manager.updateAppWidget(appWidgetId, views)
            }
        }
    }

    fun resolveLayoutSize(options: Bundle?, defaultSize: WidgetSize): WidgetSize {
        val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        if (minW <= 0 || minH <= 0) return defaultSize
        return when {
            minW >= 210 && minH >= 165 -> WidgetSize.LARGE
            minW >= 210 -> WidgetSize.MEDIUM
            else -> WidgetSize.COMPACT
        }
    }

    fun requestPinWidget(context: Context, size: WidgetSize): Boolean {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)
        if (!manager.isRequestPinAppWidgetSupported) return false
        val providerClass = when (size) {
            WidgetSize.COMPACT -> CarLensCompactWidgetProvider::class.java
            WidgetSize.MEDIUM -> CarLensMediumWidgetProvider::class.java
            WidgetSize.LARGE -> CarLensLargeWidgetProvider::class.java
        }
        val component = ComponentName(appContext, providerClass)
        return manager.requestPinAppWidget(component, null, null)
    }

    private suspend fun loadSnapshot(appContext: Context): WidgetDataSnapshot {
        val ep = EntryPointAccessors.fromApplication(appContext, WidgetEntryPoint::class.java)
        val settings = ep.settingsRepo().current()
        val vehicles = ep.vehicleRepo().getVehicles().filter { !it.archived }
        val selected = vehicles.firstOrNull { it.id == settings.selectedVehicleId }
            ?: vehicles.firstOrNull()
        if (selected == null) {
            return WidgetDataSnapshot(
                settings = settings,
                vehicle = null,
                mileage = MileageSnapshot.UNKNOWN,
                fuelEconomy = FuelEconomyReport.EMPTY,
                monthCost = null,
                nextMaintenance = null,
                nextRenewal = null,
            )
        }

        val clock = ep.clock()
        val today = LocalDate.now(clock)
        val readings = ep.odometerRepo().getReadings(selected.id)
        val mileage = MaintenanceEvaluator.mileageSnapshot(readings, today)
        val entries = ep.fuelRepo().getEntries(selected.id)
        val economy = FuelEconomyCalculator.calculate(entries)
        val expenses = ep.expenseRepo().getExpenses(selected.id)
        val monthCost = CostSummarizer.month(
            expenses = expenses,
            readings = readings,
            month = YearMonth.now(clock),
            view = CostView.RUNNING_COSTS
        )
        val maintenance = ep.evaluateMaintenance().now(selected.id).firstOrNull()
        val renewal = ep.evaluateRenewals().now(selected.id)
            .sortedWith(
                compareByDescending<DocumentStatus> { it.state.ordinal }
                    .thenBy { it.daysRemaining ?: Long.MAX_VALUE }
            )
            .firstOrNull()

        return WidgetDataSnapshot(
            settings = settings,
            vehicle = selected,
            mileage = mileage,
            fuelEconomy = economy,
            monthCost = monthCost,
            nextMaintenance = maintenance,
            nextRenewal = renewal,
        )
    }

    private fun buildRemoteViews(
        context: Context,
        appWidgetId: Int,
        size: WidgetSize,
        snapshot: WidgetDataSnapshot,
    ): RemoteViews {
        val layoutId = when (size) {
            WidgetSize.COMPACT -> R.layout.widget_carlens_compact
            WidgetSize.MEDIUM -> R.layout.widget_carlens_medium
            WidgetSize.LARGE -> R.layout.widget_carlens_large
        }
        val views = RemoteViews(context.packageName, layoutId)
        val vehicle = snapshot.vehicle
        val settings = snapshot.settings
        val vehicleId = vehicle?.id

        // Vehicle header
        views.setTextViewText(R.id.widget_vehicle_name, vehicle?.name ?: "CarLens")
        val rawPlate = vehicle?.plate?.takeIf { it.isNotBlank() }
        if (rawPlate != null) {
            views.setViewVisibility(R.id.widget_plate, View.VISIBLE)
            views.setTextViewText(
                R.id.widget_plate,
                if (settings.hidePlate) "••• ••••" else rawPlate.uppercase()
            )
        } else {
            views.setViewVisibility(R.id.widget_plate, View.GONE)
        }

        val currentKm = snapshot.mileage.currentKm
        views.setTextViewText(
            R.id.widget_odometer,
            if (currentKm != null) Units.formatKm(currentKm) else "No odometer"
        )

        // Maintenance summary (all 3 sizes)
        val maint = snapshot.nextMaintenance
        if (maint != null) {
            views.setTextViewText(R.id.widget_maint_badge, maint.state.label.uppercase())
            views.setTextColor(R.id.widget_maint_badge, stateColorInt(context, maint.state))
            views.setTextViewText(R.id.widget_maint_title, maint.rule.task)
            if (size != WidgetSize.COMPACT) {
                views.setTextViewText(R.id.widget_maint_subtitle, maint.summary)
            }
        } else {
            views.setTextViewText(R.id.widget_maint_badge, "CARE")
            views.setTextColor(
                R.id.widget_maint_badge,
                ContextCompat.getColor(context, R.color.widget_text_secondary)
            )
            views.setTextViewText(R.id.widget_maint_title, "No maintenance rules")
            if (size != WidgetSize.COMPACT) {
                views.setTextViewText(R.id.widget_maint_subtitle, "Tap to add reminders")
            }
        }

        // Standard (4x2) and Dashboard (4x3) metrics
        if (size == WidgetSize.MEDIUM || size == WidgetSize.LARGE) {
            val overallKmPerL = snapshot.fuelEconomy.overallKmPerL
            val overallL100 = snapshot.fuelEconomy.overallLPer100
            if (overallKmPerL != null && overallL100 != null) {
                views.setTextViewText(
                    R.id.widget_km_per_l,
                    "${Units.formatKmPerL(overallKmPerL)} km/L"
                )
                views.setTextViewText(
                    R.id.widget_l_per_100,
                    "${Units.formatLPer100(overallL100)} L/100 km"
                )
            } else {
                views.setTextViewText(R.id.widget_km_per_l, "— km/L")
                views.setTextViewText(R.id.widget_l_per_100, "Need 2 full tanks")
            }

            val monthTotal = snapshot.monthCost?.totalSen ?: 0L
            val monthCount = snapshot.monthCost?.expenses?.size ?: 0
            val monthRate = snapshot.monthCost?.costPerKmSen
            val fuelRate = snapshot.fuelEconomy.costPerKmSen

            views.setTextViewText(
                R.id.widget_month_spend,
                Units.formatRmCompact(monthTotal, settings.hideAmounts)
            )

            if (size == WidgetSize.MEDIUM) {
                val subText = if (monthRate != null) {
                    Units.formatRmPerKm(monthRate, settings.hideAmounts)
                } else {
                    "$monthCount ${if (monthCount == 1) "record" else "records"}"
                }
                views.setTextViewText(R.id.widget_cost_per_km, subText)
            } else {
                views.setTextViewText(
                    R.id.widget_month_count,
                    "$monthCount ${if (monthCount == 1) "record" else "records"}"
                )
                views.setTextViewText(
                    R.id.widget_cost_per_km,
                    monthRate?.let { Units.formatRmPerKm(it, settings.hideAmounts) } ?: "—"
                )
                views.setTextViewText(
                    R.id.widget_fuel_cost_km,
                    fuelRate?.let { "Fuel ${Units.formatRmPerKm(it, settings.hideAmounts)}" }
                        ?: "Add fill-ups"
                )
            }

            views.setOnClickPendingIntent(
                R.id.widget_btn_refresh,
                refreshPendingIntent(context, appWidgetId)
            )
            views.setOnClickPendingIntent(
                R.id.widget_fuel_box,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_FUEL)
            )
            views.setOnClickPendingIntent(
                R.id.widget_cost_box,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_COSTS)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_log_km,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.UPDATE_MILEAGE)
            )
        }

        // Dashboard (4x3) renewal box & extra KPI/action
        if (size == WidgetSize.LARGE) {
            val docStatus = snapshot.nextRenewal
            if (docStatus != null) {
                val doc = docStatus.document
                val expiry = doc.expiryDate
                val days = docStatus.daysRemaining
                views.setTextViewText(R.id.widget_doc_badge, docStatus.state.label.uppercase())
                views.setTextColor(R.id.widget_doc_badge, stateColorInt(context, docStatus.state))
                views.setTextViewText(
                    R.id.widget_doc_title,
                    doc.title.ifBlank { doc.type.label }
                )
                val docSub = when {
                    days != null && days < 0 -> "Expired ${-days} days ago"
                    days != null -> "In $days days (${expiry?.format(shortDateFmt) ?: ""})"
                    expiry != null -> "Expires ${expiry.format(shortDateFmt)}"
                    else -> "No expiry set"
                }
                views.setTextViewText(R.id.widget_doc_subtitle, docSub)
            } else {
                views.setTextViewText(R.id.widget_doc_badge, "GARAGE")
                views.setTextColor(
                    R.id.widget_doc_badge,
                    ContextCompat.getColor(context, R.color.widget_text_secondary)
                )
                views.setTextViewText(R.id.widget_doc_title, "No documents tracked")
                views.setTextViewText(
                    R.id.widget_doc_subtitle,
                    "Add road tax or insurance in Garage"
                )
            }

            views.setOnClickPendingIntent(
                R.id.widget_rate_box,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_COSTS)
            )
            views.setOnClickPendingIntent(
                R.id.widget_doc_box,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_GARAGE)
            )
            views.setOnClickPendingIntent(
                R.id.widget_btn_add_expense,
                actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.ADD_EXPENSE)
            )
        }

        // Common click bindings
        views.setOnClickPendingIntent(
            R.id.widget_root,
            actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_HOME)
        )
        views.setOnClickPendingIntent(
            R.id.widget_odometer,
            actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_HOME)
        )
        views.setOnClickPendingIntent(
            R.id.widget_maint_box,
            actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.OPEN_CARE)
        )
        views.setOnClickPendingIntent(
            R.id.widget_btn_add_fuel,
            actionPendingIntent(context, appWidgetId, vehicleId, WidgetAction.ADD_FUEL)
        )

        return views
    }

    private fun stateColorInt(context: Context, state: DueState): Int {
        val res = when (state) {
            DueState.OVERDUE -> R.color.widget_status_red
            DueState.DUE, DueState.DUE_SOON -> R.color.widget_status_amber
            DueState.UP_TO_DATE -> R.color.widget_status_green
            DueState.MILEAGE_UNKNOWN -> R.color.widget_text_secondary
        }
        return ContextCompat.getColor(context, res)
    }

    private fun actionPendingIntent(
        context: Context,
        appWidgetId: Int,
        vehicleId: String?,
        action: WidgetAction,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_WIDGET_ACTION, action.name)
            if (vehicleId != null) putExtra(EXTRA_VEHICLE_ID, vehicleId)
        }
        val requestCode = appWidgetId * 100 + action.ordinal + 1
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun refreshPendingIntent(context: Context, appWidgetId: Int): PendingIntent {
        val intent = Intent(context, CarLensMediumWidgetProvider::class.java).apply {
            action = ACTION_REFRESH_WIDGETS
        }
        return PendingIntent.getBroadcast(
            context,
            90_000 + appWidgetId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
