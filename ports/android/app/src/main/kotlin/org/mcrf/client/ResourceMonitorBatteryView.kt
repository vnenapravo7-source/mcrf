package org.mcrf.client

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.view.View
import android.widget.LinearLayout

/** Charge state and measured MCRF work, shown inline in the resource monitor. */
internal class ResourceMonitorBatteryView(private val activity: MainActivity) : LinearLayout(activity) {
    private val charge = activity.text("", 13, Loft.INK).apply { tag = "resource-monitor-battery-charge" }
    private val actionStatus = activity.text("Загружаем замеры…", 12, Loft.MUTED)
    private val accountingSettings = activity.button("Настройки учёта", false).apply {
        tag = "resource-monitor-accounting-settings"
        visibility = View.GONE
        setOnClickListener { AdaptivePolicyUi.show(activity) { refresh() } }
    }
    private val actionRows = BatteryCostReport.Action.entries.associateWith { action ->
        activity.text("", 13, Loft.INK).apply {
            tag = "resource-monitor-cost-" + action.name
            visibility = View.GONE
        }
    }
    private val limits = activity.text("CPU потока MCRF и длительность действий. Энергия не измеряется.", 12, Loft.MUTED)
        .apply { visibility = View.GONE }
    private var generation = 0
    private val refresh = Runnable { refresh() }

    init {
        tag = "resource-monitor-battery"
        orientation = VERTICAL
        addHeading("Батарея")
        addView(charge, activity.space(0, 0))
        addHeading("Замеры действий MCRF")
        addView(actionStatus, activity.space(0, 0))
        addView(accountingSettings, activity.space(6, 0))
        actionRows.values.forEach { addView(it, activity.space(0, 6)) }
        addView(limits, activity.space(2, 2))
    }

    private fun addHeading(label: String) {
        addView(activity.text(label, 14, Loft.INK).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            isAccessibilityHeading = true
        }, activity.space(12, 4))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        generation++
        refresh()
    }

    override fun onDetachedFromWindow() {
        generation++
        removeCallbacks(refresh)
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        if (!isAttachedToWindow || activity.isFinishing || activity.isDestroyed) return
        val attached = generation
        val context = activity.applicationContext
        val battery = try { context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
            catch (_: SecurityException) { null }
        val batteryPresent = battery?.takeIf { it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) }
        val percent = resourceBatteryPercent(
            batteryPresent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1,
            batteryPresent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1,
        )
        val charging = when (batteryPresent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "Заряжается"
            BatteryManager.BATTERY_STATUS_FULL -> "Заряжена"
            BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Без зарядки"
            else -> null
        }
        val chargeText = listOfNotNull(percent?.let { "Заряд " + it + "%" }, charging).joinToString(" · ")
        val currentCharge = chargeText.ifEmpty { "Уровень заряда недоступен" }
        if (charge.text.toString() != currentCharge) charge.text = currentCharge

        AndroidDeployIo.submit({
            val ledger = UsageQuotaStore.local(context)
            ledger.enabled() to BatteryCostReport.measuredRows(ledger.batteryRows())
        }) { result ->
            if (!isAttachedToWindow || attached != generation || activity.isFinishing || activity.isDestroyed) return@submit
            result.onSuccess { (enabled, rows) ->
                val message = when {
                    !enabled && rows.isNotEmpty() -> "Новые замеры приостановлены. Ниже показаны сохранённые данные."
                    !enabled -> "Включите «Учёт действий и трафика» в настройках ниже. MCRF начнёт сохранять время выполнения действий и нагрузку CPU."
                    rows.isEmpty() -> "Учёт включён. Замеры появятся после первых действий MCRF, например после подключения или проверки серверов."
                    else -> ""
                }
                updateActions(message, rows, showAccountingSettings = !enabled)
            }.onFailure { updateActions("Не удалось прочитать замеры.", emptyMap()) }
            removeCallbacks(refresh)
            postDelayed(refresh, 12_000L)
        }
    }

    private fun updateActions(
        message: String,
        rows: Map<BatteryCostReport.Action, BatteryCostReport.Row>,
        showAccountingSettings: Boolean = false,
    ) {
        if (actionStatus.text.toString() != message) actionStatus.text = message
        actionStatus.visibility = if (message.isEmpty()) View.GONE else View.VISIBLE
        accountingSettings.visibility = if (showAccountingSettings) View.VISIBLE else View.GONE
        actionRows.forEach { (action, view) ->
            val row = rows[action]
            view.visibility = if (row == null) View.GONE else View.VISIBLE
            if (row != null) {
                val summary = row.action + " · " + row.frequency + "\n" + row.impact.replace("\n", " · ")
                if (view.text.toString() != summary) view.text = summary
            }
        }
        limits.visibility = if (rows.isEmpty()) View.GONE else View.VISIBLE
    }
}
