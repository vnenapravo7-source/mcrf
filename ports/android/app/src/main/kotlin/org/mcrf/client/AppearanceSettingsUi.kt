package org.mcrf.client

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar

/** Appearance-only controls. MainActivity owns navigation and screen reconstruction. */
internal object AppearanceSettingsUi {
    fun expressiveSearchField(activity:MainActivity,query:EditText)=with(activity) {
        LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            background=CompactUi.choiceBackground(activity)
            query.background=null
            query.gravity=Gravity.CENTER_VERTICAL or Gravity.START
            query.includeFontPadding=true
            query.setPaddingRelative(dp(14),dp(8),dp(4),dp(8))
            query.showSoftInputOnFocus=true
            query.setOnClickListener {
                if(query.requestFocus()) {
                    val ime=getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    if(android.os.Build.VERSION.SDK_INT>=30) {
                        val controller=query.windowInsetsController
                        if(controller!=null)controller.show(android.view.WindowInsets.Type.ime())
                        else ime?.showSoftInput(query,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                    } else ime?.showSoftInput(query,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                }
            }
            addView(query,LinearLayout.LayoutParams(0,-2,1f))
            val clear=iconButton("close","Очистить поиск").apply {
                tag="help-clear"
                visibility=if(query.text.isEmpty())View.GONE else View.VISIBLE
                setOnClickListener {query.text.clear();query.requestFocus()}
            }
            addView(clear,LinearLayout.LayoutParams(dp(48),dp(48)))
            addView(iconButton("microphone","Голосовой ввод без сети").apply {
                tag="help-voice"
                setOnClickListener {LocalVoiceSearch.show(activity,query)}
            },LinearLayout.LayoutParams(dp(48),dp(48)))
            query.addTextChangedListener(object:TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) {
                    val visibility=if(s.isNullOrEmpty())View.GONE else View.VISIBLE
                    if(clear.visibility!=visibility)clear.visibility=visibility
                }
                override fun afterTextChanged(s:Editable?)=Unit
            })
        }
    }

    fun interfaceMode(activity:MainActivity,onChanged:()->Unit):LinearLayout=with(activity) {
        if(TvUi.detected(this))return@with LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            tag="appearance-interface-mode"
            addView(text("ТВ-режим · определён автоматически",14,Loft.INK))
        }
        fun selected()=if(TvUi.manual(this))ExperienceMode.entries.size else ExperienceModeStore(this).load().ordinal
        val choice=picker((ExperienceMode.entries.map {it.title}+TvUi.TITLE).toTypedArray(),selected()).apply {tag="experience-mode"}
        var restoring=false
        choice.onItemSelectedListener=object:AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent:AdapterView<*>?)=Unit
            override fun onItemSelected(parent:AdapterView<*>?,view:View?,position:Int,id:Long) {
                if(restoring||position==selected())return
                val previous=selected()
                if(working()) {
                    restoring=true;choice.setSelection(previous);restoring=false
                    return
                }
                val next=ExperienceMode.entries.getOrNull(position)
                val wasTv=TvUi.manual(this@with)
                val toTv=next==null
                runAfterSuccess({
                    check(prefs.edit().putBoolean(TvUi.MANUAL,toTv).apply {
                        if(next!=null)putString(ExperienceModeStore.KEY,next.id)
                    }.commit()) {"Не удалось сохранить режим интерфейса."}
                    ""
                },false,Runnable {if(wasTv!=toTv)recreate() else onChanged()})
            }
        }
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL;tag="appearance-interface-mode"
            addView(text("Режим интерфейса",14,Loft.INK),space(0,6))
            addView(choice,space(0,0))
        }
    }

    fun block(activity:MainActivity,title:String,key:String,content:()->View):LinearLayout=with(activity) {
        card().apply {
            tag=key
            addView(text(title,17,Loft.INK).apply {
                tag="$key-toggle";isAccessibilityHeading=true
            },space(0,10))
            addView(content())
        }
    }

    fun choiceButton(activity:MainActivity,label:String,value:String,tagName:String,open:(View)->Unit):View=with(activity) {
        button(value,false).apply {
            tag=tagName
            minimumHeight=dp(48)
            gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
            contentDescription="$label. $value"
            val arrow=icon("down",Loft.MUTED).apply {setBounds(0,0,dp(16),dp(16))}
            setCompoundDrawablesRelative(null,null,arrow,null)
            compoundDrawablePadding=dp(12)
            setOnClickListener {if(!working())open(this)}
        }
    }

    fun choice(
        activity:MainActivity,label:String,options:List<String>,selection:Int,tagName:String,onSelected:(Int)->Unit,
    ):View=choiceButton(activity,label,options[selection],tagName){anchor->
        DropdownPopup.show(activity,anchor,label,options.map {DropdownPopup.Item(it)},selection,changed=onSelected)
    }

    fun theme(activity:MainActivity):LinearLayout=with(activity) {
        val current=HomeUiTheme.mode(prefs)
        fun select(next:HomeUiTheme.Mode){
            HomeUiTheme.editMode(prefs,next).apply()
            applyUserThemeColors()
        }
        block(this,"Тема","appearance-theme-card") {
            LinearLayout(this).apply {
                gravity=android.view.Gravity.CENTER_VERTICAL
                val concepts=listOf(HomeUiTheme.Mode.TERMINAL,HomeUiTheme.Mode.SWISS,HomeUiTheme.Mode.BRUTALIST)
                val families=HomeUiTheme.Family.entries.filter {it.concept==null}+HomeUiTheme.Family.TERMINAL
                val family=if(current in concepts)HomeUiTheme.Family.TERMINAL else current.family
                val titles=families.map {if(it.concept==null)it.title else "Classic 2.0"}
                addView(choice(this@with,"Тема",titles,families.indexOf(family),"appearance-theme"){index->
                    val chosen=families[index]
                    select(if(chosen.concept!=null&&current in concepts)current else HomeUiTheme.changeFamily(current,chosen))
                }.apply {
                    if(this is android.widget.TextView){
                        maxLines=2
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        setPaddingRelative(dp(10),paddingTop,dp(10),paddingBottom)
                        compoundDrawablePadding=dp(8)
                        setAutoSizeTextTypeUniformWithConfiguration(12,14,1,android.util.TypedValue.COMPLEX_UNIT_SP)
                    }
                },LinearLayout.LayoutParams(0,-2,1f))
                val alternate=current.alternate
                val glyph=if(current.orbit&&alternate)"moon-gradient"else if(current.light)"sun"else"moon"
                val description=if(current.orbit) {
                    if(alternate)"Включить чёрную AMOLED Орбиту"else"Включить AMOLED Орбиту с фоном"
                }else if(current.light)"Включить тёмную тему"else"Включить светлую тему"
                if(current in concepts){
                    val next=concepts[(concepts.indexOf(current)+1)%concepts.size]
                    val concept=requireNotNull(current.family.concept)
                    addView(android.widget.FrameLayout(this@with).apply {
                        tag="appearance-theme-classic2-variant"
                        contentDescription="${current.label}. Включить ${next.label}"
                        isFocusable=true
                        background=flat(Loft.FIELD,8,Loft.LINE)
                        foreground=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Loft.ripple()),null,flat(android.graphics.Color.WHITE,8,0))
                        clipToOutline=true
                        val preview=if(concept==HomeUiTheme.Concept.TERMINAL)
                            android.widget.ImageView(this@with).apply {
                                setImageDrawable(icon("logs",Loft.ACCENT));scaleType=android.widget.ImageView.ScaleType.CENTER_INSIDE
                            }
                        else ConceptServerArt(this@with,concept).apply {tag=null;update(current.key,true)}
                        preview.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        addView(preview,android.widget.FrameLayout.LayoutParams(-1,-1))
                        setOnClickListener {if(!working())select(next)}
                    },LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(8)})
                }else addView(iconButton(glyph,description).apply {
                    tag="appearance-theme-brightness"
                    setOnClickListener {if(!working())select(HomeUiTheme.variant(current.family,!alternate))}
                },LinearLayout.LayoutParams(dp(48),dp(48)).apply {marginStart=dp(8)})
            }
        }
    }

    fun expressiveWallpaper(activity:MainActivity)=with(activity) {
        val configured=prefs.getBoolean(ExpressiveWallpaper.ENABLED,false)
        val rows=SettingsUiNodes(activity)
        ExpressiveSettingsGroup(activity,"expressive-wallpaper-card").apply {
            addRow(rows.actionRow("Фон",if(configured)"Выбрано изображение"else "Выбрать изображение",
                "wallpaper","Выбрать изображение") {
                val picker=android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
                    .setType("image/*").addCategory(android.content.Intent.CATEGORY_OPENABLE)
                try {startActivityForResult(picker,ExpressiveWallpaper.REQUEST)}
                catch(_:android.content.ActivityNotFoundException){toast("На устройстве нет приложения для выбора изображения.")}
            }.apply {tag="expressive-wallpaper-choose"})
            addRow(android.widget.HorizontalScrollView(activity).apply {
                tag="expressive-wallpaper-presets"
                isHorizontalScrollBarEnabled=false
                overScrollMode=View.OVER_SCROLL_NEVER
                addView(LinearLayout(activity).apply {
                    setPaddingRelative(dp(16),dp(10),dp(16),dp(10))
                    ExpressiveWallpaper.presets.forEachIndexed {index,preset->
                        addView(android.widget.ImageButton(activity).apply {
                            tag="expressive-wallpaper-preview-$index"
                            contentDescription="Фон ${index+1} из ${ExpressiveWallpaper.presets.size}"
                            scaleType=android.widget.ImageView.ScaleType.CENTER_CROP
                            setPadding(0,0,0,0)
                            stateListAnimator=null
                            background=DashboardUi.surface(activity,Loft.selection(),12)
                            outlineProvider=android.view.ViewOutlineProvider.BACKGROUND
                            clipToOutline=true
                            setImageResource(preset.preview)
                            foreground=DashboardUi.clickableSurface(activity,android.graphics.Color.TRANSPARENT,12)
                            setOnClickListener {
                                if(!activity.working())runAfterSuccess(MainActivity.Operation {
                                    ExpressiveWallpaper.installPreset(activity,preset)
                                    ""
                                },false,Runnable {
                                    prefs.edit().putBoolean(ExpressiveWallpaper.ENABLED,true).apply()
                                    refreshWallpaperAppearance()
                                })
                            }
                        },LinearLayout.LayoutParams(dp(58),dp(80)).apply {if(index>0)marginStart=dp(8)})
                    }
                })
            })
            if(configured) {
                if(wallpaperSettingsSearchRequested())expressiveWallpaperSettingsExpanded=true
                val group=this
                val settings=LinearLayout(activity).apply {
                    tag="expressive-wallpaper-adjustments"
                    orientation=LinearLayout.VERTICAL
                    visibility=if(expressiveWallpaperSettingsExpanded)View.VISIBLE else View.GONE
                    addView(toggleRow(activity,ExpressiveWallpaper.MATCH_COLORS,"Подстраивать цвета под обои",true))
                    for(option in ExpressiveWallpaper.Option.entries) {
                        addView(expressiveSlider(activity,option.key,option.title,option.range,option.default).apply {
                            setPaddingRelative(dp(16),dp(12),dp(16),dp(4))
                        })
                    }
                    addView(toggleRow(activity,ExpressiveWallpaper.GRAYSCALE_OFFLINE,"Чёрно-белый фон без подключения",false))
                    addView(rows.actionRow("Убрать фон","","trash","Убрать фон",::removeExpressiveWallpaper)
                        .apply {tag="expressive-wallpaper-remove"})
                }
                fun updateDisclosure(row:LinearLayout) {
                    row.getChildAt(row.childCount-1).rotation=if(expressiveWallpaperSettingsExpanded)-90f else 90f
                    if(android.os.Build.VERSION.SDK_INT>=30)row.stateDescription=if(expressiveWallpaperSettingsExpanded)"Развёрнуто" else "Свёрнуто"
                }
                addRow(rows.actionRow("Настройки фона","","arrow","Настройки фона") {
                    expressiveWallpaperSettingsExpanded=!expressiveWallpaperSettingsExpanded
                    settings.visibility=if(expressiveWallpaperSettingsExpanded)View.VISIBLE else View.GONE
                    updateDisclosure(group.findViewWithTag("expressive-wallpaper-disclosure"))
                    group.updateRows()
                }.apply {tag="expressive-wallpaper-disclosure";updateDisclosure(this)})
                addRow(settings)
            }
            updateRows()
        }
    }

    private fun expressiveSwitch(activity:MainActivity,key:String,label:String,default:Boolean)=with(activity) {
        android.widget.Switch(this).apply {
            tag=key
            text=label
            isChecked=prefs.getBoolean(key,default)
            tune(this)
            setOnCheckedChangeListener {control,enabled->
                DashboardUi.selectionFeedback(control)
                prefs.edit().putBoolean(key,enabled).apply()
                if(key==ExpressiveWallpaper.MATCH_COLORS)activity.applyUserThemeColors() else activity.render()
            }
        }
    }

    fun expressiveNavigation(activity:MainActivity)=with(activity) {
        ExpressiveSettingsGroup(activity,"expressive-navigation-card").apply {
            addRow(toggleRow(activity,"sectionSwipesEnabled","Включить свайпы разделов",true))
            if(android.os.Build.VERSION.SDK_INT>=31) {
                addRow(toggleRow(activity,ExpressiveBackdrop.ENABLED,"Размытие под плавающей панелью",true))
                if(prefs.getBoolean(ExpressiveBackdrop.ENABLED,true)) {
                    addRow(expressiveSlider(activity,ExpressiveBackdrop.INTENSITY,"Интенсивность размытия",ExpressiveBackdrop.intensityRange,
                        ExpressiveBackdrop.DEFAULT_INTENSITY),padding=16)
                }
            }
            updateRows()
        }
    }

    private fun toggleRow(activity:MainActivity,key:String,label:String,default:Boolean)=LinearLayout(activity).apply {
        setPaddingRelative(activity.dp(16),activity.dp(4),activity.dp(16),activity.dp(4))
        addView(expressiveSwitch(activity,key,label,default),LinearLayout.LayoutParams(-1,-2))
    }

    private fun expressiveSlider(activity:MainActivity,key:String,title:String,range:IntRange,default:Int)=with(activity) {
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val sliderId=View.generateViewId()
            fun selected()=prefs.getInt(key,default).coerceIn(range)
            val initial=selected()
            fun caption(value:Int)="$title · $value%"
            val label=text(caption(initial),14,Loft.INK).apply {labelFor=sliderId}
            addView(label)
            addView(SeekBar(activity).apply {
                id=sliderId
                tag=key
                contentDescription=title
                min=range.first
                max=range.last
                progress=initial
                minimumHeight=dp(48)
                progressTintList=ColorStateList.valueOf(Loft.ACCENT)
                thumb=GradientDrawable().apply {
                    setSize(dp(4),dp(18))
                    cornerRadius=dp(2).toFloat()
                    setColor(Loft.ACCENT)
                }
                thumbOffset=dp(2)
                val refresh=Runnable {if(isAttachedToWindow)activity.render()}
                var dragging=false
                var tick=initial/5
                fun save(value:Int) {
                    if(selected()==value)return
                    prefs.edit().putInt(key,value).apply()
                    removeCallbacks(refresh)
                    postDelayed(refresh,250)
                }
                setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                    override fun onStartTrackingTouch(bar:SeekBar) {
                        dragging=true
                        bar.removeCallbacks(refresh)
                    }
                    override fun onProgressChanged(bar:SeekBar,value:Int,fromUser:Boolean) {
                        label.text=caption(value)
                        if(fromUser&&value/5!=tick) {
                            tick=value/5
                            DashboardUi.selectionFeedback(bar)
                        }
                        if(fromUser&&!dragging)save(value)
                    }
                    override fun onStopTrackingTouch(bar:SeekBar) {
                        dragging=false
                        save(bar.progress)
                    }
                })
            })
        }
    }

    fun navigation(activity:MainActivity):LinearLayout=with(activity) {
        LinearLayout(this).apply {
            orientation=LinearLayout.VERTICAL
            val dashboard = dashboardLayout()
            fun addChoice(label:String,key:String,values:Map<String,String>,selected:String,tagName:String){
                val entries=values.entries.toList()
                addView(text(label,14,Loft.INK),space(0,4))
                addView(choice(this@with,label,entries.map {it.value},entries.indexOfFirst {it.key==selected},tagName){index->
                    prefs.edit().putString(key,entries[index].key).apply()
                    render()
                },space(0,10))
            }
            val position=BottomNavigationStyle.position(prefs.getString(BottomNavigationStyle.POSITION,null))
            if(!dashboard) {
                addChoice("Расположение разделов",BottomNavigationStyle.POSITION,BottomNavigationStyle.positions,position,"section-navigation-position")
                val classic2=HomeUiTheme.concept!=null
                addChoice("Оформление навигации",BottomNavigationStyle.KEY,BottomNavigationStyle.choicesFor(position,classic2),
                    BottomNavigationStyle.resolve(prefs.getString(BottomNavigationStyle.KEY,null),position,classic2),"bottom-navigation-style")
            }
            addView(android.widget.CheckBox(this@with).apply {
                tag="section-swipes-enabled"
                text="Включить свайпы разделов"
                setTextColor(Loft.INK);textSize=14f;minHeight=dp(48)
                isChecked=prefs.getBoolean("sectionSwipesEnabled",dashboardLayout())
                setOnCheckedChangeListener {_,enabled->prefs.edit().putBoolean("sectionSwipesEnabled",enabled).apply()}
            },space(0,8))
        }
    }
}
