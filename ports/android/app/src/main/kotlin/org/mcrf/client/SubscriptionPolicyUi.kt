package org.mcrf.client

import android.app.AlertDialog
import android.text.InputType
import android.widget.ScrollView

/** Per-subscription controls shared by each connection-list presentation. */
internal object SubscriptionPolicyUi {
    private data class Choice(val id: String?, val title: String)

    fun show(activity: MainActivity, id: String) = with(activity) {
        if (working()) return@with
        val subscriptions = catalogue.subscriptions()
        val sub = subscriptions.firstOrNull { it.getString("id") == id }
            ?: return@with toast("Подписка уже удалена")
        val state = routing.snapshot()
        val expected = SubscriptionRulePolicy.configuration(sub)
        val oldChoice = expected.choice
        val choices = buildList {
            add(Choice(null, "По настройкам подключения"))
            add(Choice(SubscriptionRulePolicy.MCRF, "Правила MCRF"))
            if (SubscriptionRulePolicy.effective(sub) != null) add(Choice(SubscriptionRulePolicy.OWN, "Правила этой подписки"))
            for ((group, name) in RoutingGroups.groups(state)) {
                if (RoutingGroups.isImported(group)) add(Choice(SubscriptionRulePolicy.GROUP + group, name))
            }
            for (other in subscriptions) {
                if (other.getString("id") != id && SubscriptionRulePolicy.effective(other) != null) {
                    add(Choice(SubscriptionRulePolicy.SUBSCRIPTION + other.getString("id"), SubscriptionGrouping.title(other)))
                }
            }
            for (copy in SubscriptionRulePolicy.copies(sub)) {
                add(Choice(SubscriptionRulePolicy.COPY + copy.getString("id"), copy.getString("name")))
            }
            if (none { it.id == oldChoice }) add(Choice(oldChoice, "Сохранённая группа недоступна"))
        }
        var selected = choices.first { it.id == oldChoice }
        val body = EditorLayout.body(this)
        val selector = button(selected.title, false).apply {
            tag = "subscription-routing-choice"; maxLines = 2
            setOnClickListener {
                val items = choices.map { it.title }.toTypedArray()
                ThemedDialogBuilder(this@with).setTitle("Группа правил")
                    .setSingleChoiceItems(items, choices.indexOf(selected)) { dialog, index ->
                        selected = choices[index]
                        text = selected.title
                        dialog.dismiss()
                    }.setNegativeButton("Отмена", null).show()
            }
        }
        val interval = editor("Общий интервал").apply {
            tag = "subscription-update-interval"
            inputType = InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            setText(expected.interval?.toString().orEmpty())
        }
        val updateActions = linkedMapOf(
            SubscriptionRulePolicy.UpdateAction.ASK to "Спрашивать",
            SubscriptionRulePolicy.UpdateAction.REPLACE to "Заменять",
            SubscriptionRulePolicy.UpdateAction.KEEP to "Сохранять мои правки",
            SubscriptionRulePolicy.UpdateAction.COPY_UPDATE to "Создавать обновлённую копию"
        )
        var updateAction = expected.updateAction
        val actionSelector = button(updateActions.getValue(updateAction),false).apply {
            tag = "subscription-rules-update-action"; maxLines = 2
            setOnClickListener {
                val actions = updateActions.keys.toList()
                ThemedDialogBuilder(this@with).setTitle("Провайдер обновил правила")
                    .setSingleChoiceItems(updateActions.values.toTypedArray(),actions.indexOf(updateAction)) { dialog,index ->
                        updateAction = actions[index]
                        text = updateActions.getValue(updateAction)
                        dialog.dismiss()
                    }.setNegativeButton("Отмена",null).show()
            }
        }
        EditorLayout.field(this,body,"Группа правил",selector)
        EditorLayout.field(this,body,"Обновление, минут",interval)
        body.addView(text("Пустое поле — общий интервал. 0 — вручную. Минимум для автообновления — 30 минут.",12,Loft.MUTED),space(2,8))
        EditorLayout.field(this,body,"При обновлении правил с моими правками",actionSelector)
        if (SubscriptionRulePolicy.pending(sub)) body.addView(button("Рассмотреть обновление правил",false).apply {
            tag = "subscription-rule-review-open"
            setOnClickListener { review(activity,id) }
        },space(4,0))
        val generation = ProfileStore.generation(this)
        val dialog = ThemedDialogBuilder(this).setTitle("Правила и автообновление")
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            save.setOnClickListener {
                val value = interval.text.toString().trim()
                val minutes = value.toIntOrNull()
                try {
                    require(value.isEmpty() || minutes != null) { "Введите целое число минут." }
                    minutes?.let(SubscriptionSchedule::validateMinutes)
                } catch (error:IllegalArgumentException) {
                    interval.error = error.message
                    return@setOnClickListener
                }
                val chosen = selected.id
                val options = SubscriptionRulePolicy.Configuration(chosen,minutes,updateAction)
                save.isEnabled = false
                runAfterSuccess(MainActivity.Operation {
                    require(ProfileStore.generation(this) == generation) { "Настройки восстановлены. Откройте меню заново." }
                    val groupId = chosen?.takeIf { it.startsWith(SubscriptionRulePolicy.GROUP) }?.removePrefix(SubscriptionRulePolicy.GROUP)
                    require(chosen == oldChoice || groupId == null || RoutingGroups.importedSettings(routing.snapshot(),groupId) != null) {
                        "Импортированная группа удалена."
                    }
                    catalogue.configureSubscriptionPolicy(id,options,expected,generation)
                    val schedule = runCatching { SubscriptionUpdates.scheduleMinutes(this,SubscriptionOptionsStore.load(this).intervalMinutes) }
                    if (schedule.isSuccess) "Настройки подписки сохранены" else "Настройки сохранены. Android пока не принял расписание."
                },true,Runnable { dialog.dismiss() },Runnable { save.isEnabled=true })
            }
        }
        dialog.show()
    }

    fun review(activity:MainActivity,id:String) = with(activity) {
        val sub = catalogue.subscriptions().firstOrNull { it.getString("id") == id }
        if (sub == null || !SubscriptionRulePolicy.pending(sub)) return@with
        val expected = SubscriptionRulePolicy.fingerprint(requireNotNull(SubscriptionRulePolicy.provider(sub)).getJSONObject("settings"))
        val generation = ProfileStore.generation(this)
        val decisions = SubscriptionRulePolicy.Decision.entries
        val labels = arrayOf("Заменить правила", "Сохранить мои правки", "Сохранить обновление отдельной копией")
        ThemedDialogBuilder(this).setTitle("Провайдер обновил правила")
            .setItems(labels) { _, index ->
                run(MainActivity.Operation {
                    catalogue.resolveSubscriptionRules(id,expected,decisions[index],generation)
                    when (decisions[index]) {
                        SubscriptionRulePolicy.Decision.REPLACE -> "Приняты правила провайдера"
                        SubscriptionRulePolicy.Decision.KEEP -> "Ваши правки сохранены"
                        SubscriptionRulePolicy.Decision.COPY_UPDATE -> "Копия доступна в списке полученных правил"
                    }
                })
            }.setNegativeButton("Позже",null).show()
    }
}