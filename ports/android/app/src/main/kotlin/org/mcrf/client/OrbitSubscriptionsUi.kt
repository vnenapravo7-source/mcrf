package org.mcrf.client

import android.content.res.ColorStateList
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import org.json.JSONObject

internal object OrbitSubscriptionsUi {
    fun row(activity:MainActivity,title:String,hidden:Boolean,prefix:String,close:()->Unit,
            toggle:()->Unit,edit:()->Unit,remove:()->Unit)=LinearLayout(activity).apply {
        gravity=Gravity.CENTER_VERTICAL;tag=prefix
        addView(activity.text(title,13,Loft.INK).apply {
            maxLines=2;ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(0,-2,1f))
        fun action(icon:String,label:String,suffix:String,run:()->Unit){
            addView(activity.iconButton(icon,label,20).apply {
                tag="$prefix-$suffix";setOnClickListener {close();run()}
            },LinearLayout.LayoutParams(activity.dp(48),activity.dp(48)))
        }
        action(if(hidden)"eye-off"else"eye",if(hidden)"Показать все серверы подписки"else"Скрыть все серверы подписки","visibility",toggle)
        action("edit","Настройки подписки","edit",edit)
        action("trash","Удалить подписку","delete",remove)
    }
    private fun button(activity:MainActivity,open:(View)->Unit)=with(activity) {
        StandardButtons.style(this,Button(this),"Подписки").apply {
            tag="orbit-subscriptions"
            gravity=Gravity.CENTER
            textSize=13f
            includeFontPadding=false
            setSingleLine(true)
            ellipsize=TextUtils.TruncateAt.END
            minimumWidth=dp(48)
            val surface=StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),ServerOrbitPicker.controlSurface(activity,focused=true))
                addState(intArrayOf(),ServerOrbitPicker.controlSurface(activity))
            }
            background=InsetDrawable(RippleDrawable(ColorStateList.valueOf(Loft.ripple()),surface,null),0,dp(4),0,dp(4))
            setPaddingRelative(dp(12),0,dp(12),0)
            compoundDrawablePadding=dp(6)
            val arrow=icon("down",Loft.ACCENT).apply {setBounds(0,0,dp(12),dp(12))}
            setCompoundDrawablesRelative(null,null,arrow,null)
            setOnClickListener(open)
        }
    }
    fun footer(activity:MainActivity,label:View?,open:(View)->Unit)=LinearLayout(activity).apply {
        tag="server-orbit-footer";gravity=Gravity.CENTER_VERTICAL;isBaselineAligned=false
        val labelSlot=FrameLayout(activity).apply {
            if(label!=null)addView(label,FrameLayout.LayoutParams(-2,-2,Gravity.START or Gravity.CENTER_VERTICAL))
        }
        addView(labelSlot,LinearLayout.LayoutParams(0,-2,1f).apply {marginEnd=activity.dp(8)})
        addView(button(activity,open),LinearLayout.LayoutParams(-2,activity.dp(48)))
    }
    fun show(activity:MainActivity,anchor:View,subscriptions:()->List<JSONObject>,toggle:(JSONObject,()->Unit)->Unit,
             edit:(JSONObject)->Unit,remove:(JSONObject)->Unit,agent:(JSONObject)->Unit,
             rules:(JSONObject)->Unit,add:()->Unit,refresh:(JSONObject,()->Unit)->Unit,
             manual:ManualServersUi.Actions,closed:()->Unit)=with(activity) {
        var popup:PopupWindow?=null
        val scroll=ScrollView(this)
        fun dispatch(action:()->Unit){popup?.dismiss();action()}
        fun divider()=View(this).apply {setBackgroundColor(Loft.LINE)}
        fun open(content:View){
            (content.parent as? android.view.ViewGroup)?.removeView(content)
            scroll.removeAllViews();scroll.addView(content);scroll.scrollTo(0,0)
            if(popup?.isShowing!=true) {
                popup=DropdownPopup.showContent(activity,anchor,scroll,360,
                    surface=ServerOrbitPicker.controlSurface(activity)).apply {
                    setOnDismissListener {closed()}
                }
            }
        }
        fun actionRow(label:String,glyph:String,key:String,action:()->Unit)=StandardButtons.style(this,Button(this),label).apply {
            tag=key
            textSize=13f
            gravity=Gravity.START or Gravity.CENTER_VERTICAL
            background=RippleDrawable(ColorStateList.valueOf(Loft.ripple()),null,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            setPaddingRelative(dp(12),0,dp(8),0)
            val mark=icon(glyph,Loft.ACCENT).apply {setBounds(0,0,dp(18),dp(18))}
            setCompoundDrawablesRelative(mark,null,null,null)
            compoundDrawablePadding=dp(10)
            setOnClickListener {dispatch(action)}
        }
        val rows=LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            tag="orbit-subscriptions-list"
            setPaddingRelative(dp(8),dp(4),dp(8),dp(8))
        }
        lateinit var redraw:()->Unit
        redraw=redraw@{
            if(popup?.isShowing!=true)return@redraw
            val position=scroll.scrollY
            rows.removeAllViews()
            val current=subscriptions()
            rows.addView(LinearLayout(this).apply {
                gravity=Gravity.CENTER_VERTICAL
                isBaselineAligned=false
                addView(text("Подписки",17,Loft.INK).apply {
                    setPaddingRelative(dp(10),0,0,0)
                    isAccessibilityHeading=true
                },LinearLayout.LayoutParams(0,-2,1f))
                addView(actionRow("Добавить","plus","subscriptions-add",add),LinearLayout.LayoutParams(-2,dp(48)))
            },LinearLayout.LayoutParams(-1,-2))
            if(current.isEmpty())rows.addView(text("Подписок пока нет",13,Loft.MUTED),space(8,8))
            current.forEach {sub->
                val id=sub.getString("id")
                val name=SubscriptionGrouping.title(sub)
                val hidden=sub.optBoolean("hidden")
                val pending=SubscriptionRulePolicy.pending(sub)
                fun details()=LinearLayout(this).apply {
                    tag="orbit-subscription-details-$id"
                    orientation=LinearLayout.VERTICAL
                    setPaddingRelative(dp(8),dp(4),dp(8),dp(8))
                    addView(LinearLayout(this@with).apply {
                        gravity=Gravity.CENTER_VERTICAL
                        addView(iconButton("back","Вернуться к подпискам",20).apply {
                            tag="orbit-subscription-details-back"
                            setOnClickListener {open(rows);redraw()}
                        },LinearLayout.LayoutParams(dp(48),dp(48)))
                        addView(text(name,17,Loft.INK).apply {
                            maxLines=2
                            ellipsize=TextUtils.TruncateAt.END
                            isAccessibilityHeading=true
                        },LinearLayout.LayoutParams(0,-2,1f))
                    },LinearLayout.LayoutParams(-1,-2))
                    addView(divider(),LinearLayout.LayoutParams(-1,dp(1)).apply {marginStart=dp(8);marginEnd=dp(8)})
                    addView(actionRow("Редактировать","edit","orbit-subscription-edit-$id"){edit(sub)},LinearLayout.LayoutParams(-1,dp(48)))
                    addView(actionRow("Правила и обновление","routes","subscription-policy-$id"){rules(sub)},LinearLayout.LayoutParams(-1,dp(48)))
                    if(pending)addView(actionRow("Рассмотреть новые правила","diagnostic-test","subscription-review-$id"){
                        SubscriptionPolicyUi.review(activity,id)
                    },LinearLayout.LayoutParams(-1,dp(48)))
                    addView(actionRow("User-Agent","globe","orbit-subscription-agent"){agent(sub)},LinearLayout.LayoutParams(-1,dp(48)))
                    addView(actionRow("Удалить подписку","trash","orbit-subscription-remove-$id"){remove(sub)},LinearLayout.LayoutParams(-1,dp(48)))
                }
                rows.addView(divider(),LinearLayout.LayoutParams(-1,dp(1)).apply {marginStart=dp(8);marginEnd=dp(8)})
                rows.addView(LinearLayout(this).apply {
                    tag="orbit-subscription-$id"
                    gravity=Gravity.CENTER_VERTICAL
                    isBaselineAligned=false
                    minimumHeight=dp(60)
                    val more=iconButton("more","Действия подписки $name",20).apply {
                        tag="orbit-subscription-actions-$id"
                        setOnClickListener {
                            open(details().also(AppTypography::applyTree))
                        }
                    }
                    addView(LinearLayout(this@with).apply {
                        orientation=LinearLayout.VERTICAL
                        gravity=Gravity.CENTER_VERTICAL
                        minimumHeight=dp(56)
                        setPaddingRelative(dp(10),dp(6),dp(4),dp(6))
                        setOnClickListener {more.performClick()}
                        addView(text(name,15,Loft.INK).apply {
                            maxLines=2
                            ellipsize=TextUtils.TruncateAt.END
                        })
                        val status=buildList {
                            if(hidden)add("Скрыта")
                            if(pending)add("Новые правила")
                        }
                        if(status.isNotEmpty())addView(text(status.joinToString(" · "),12,Loft.MUTED),space(2,0))
                    },LinearLayout.LayoutParams(0,-2,1f))
                    addView(iconButton(if(hidden)"eye-off"else"eye",
                        if(hidden)"Показать серверы $name"else"Скрыть серверы $name",20).apply {
                        setOnClickListener {toggle(sub,redraw)}
                    },LinearLayout.LayoutParams(dp(48),dp(48)))
                    addView(iconButton("refresh","Обновить подписку $name",20).apply {
                        tag="subscription-refresh-$id"
                        setOnClickListener {refresh(sub,redraw)}
                    },LinearLayout.LayoutParams(dp(48),dp(48)))
                    addView(more,LinearLayout.LayoutParams(dp(48),dp(48)))
                },LinearLayout.LayoutParams(-1,-2))
            }
            ManualServersUi.append(activity,rows,manual,redraw)
            AppTypography.applyTree(rows)
            scroll.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw():Boolean {
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    if(popup?.isShowing==true&&rows.parent===scroll)scroll.scrollTo(0,position)
                    return true
                }
            })
        }
        open(rows)
        redraw()
    }
}
