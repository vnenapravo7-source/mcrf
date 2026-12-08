package org.mcrf.client

import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Live connection details only; no inferred IP or fabricated traffic values. */
internal class ConceptConnectionSummary(private val host:MainActivity,concept:HomeUiTheme.Concept):LinearLayout(host) {
    private val values=mutableListOf<TextView>()
    private lateinit var serverControl:LinearLayout
    init {
        orientation=VERTICAL;tag="concept-connection-summary"
        val names=listOf("Сервер","Адрес","Протокол","Трафик")
        names.chunked(2).forEach {rowNames->
            addView(object:LinearLayout(host){
                private var stacked: Boolean?=null
                override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
                    val narrow=resources.configuration.fontScale>1.3f||
                        View.MeasureSpec.getSize(widthMeasureSpec)<host.dp(340)
                    if(stacked!=narrow){
                        stacked=narrow
                        orientation=if(narrow)VERTICAL else HORIZONTAL
                        repeat(childCount){index->
                            getChildAt(index).layoutParams=LayoutParams(if(narrow)-1 else 0,-2,if(narrow)0f else 1f)
                        }
                    }
                    super.onMeasure(widthMeasureSpec,heightMeasureSpec)
                }
            }.apply {
                orientation=HORIZONTAL;isBaselineAligned=false
                rowNames.forEach {name->
                    val cell=LinearLayout(host).apply {
                        orientation=VERTICAL;setPadding(host.dp(8),host.dp(8),host.dp(8),host.dp(8));minimumHeight=host.dp(56)
                        if(concept==HomeUiTheme.Concept.BRUTALIST)background=host.flat(Loft.SURFACE,0,Loft.LINE)
                        addView(host.text(name,11,Loft.MUTED),LayoutParams(-1,-2))
                        val value=host.text("—",14,Loft.INK).apply {setTypeface(typeface,Typeface.BOLD);maxLines=Int.MAX_VALUE;setHorizontallyScrolling(false)}
                        values.add(value);addView(value,LayoutParams(-1,-2))
                        if(name=="Сервер"){
                            serverControl=this
                            isFocusable=true;isClickable=true;contentDescription="Выбрать сервер из списка ниже"
                            setOnClickListener {host.showConnectionServers()}
                        }
                    }
                    addView(cell,LayoutParams(0,-2,1f))
                }
            },LayoutParams(-1,-2))
        }
    }
    fun update(entry:ServerImport.Server?,connected:Boolean,traffic:TrafficState.Snapshot) {
        val actual=entry?.takeIf {connected}
        val data=listOf(entry?.let(ServerDisplay::name)?:"Не выбран",actual?.host?.filterNot(Char::isISOControl).orEmpty().ifBlank {"—"},
            entry?.let(ServerDisplay::protocol)?:"—",
            if(actual!=null&&traffic.available&&traffic.server==actual.name)TrafficState.total(traffic) else "—")
        values.forEachIndexed {index,view->if(view.text.toString()!=data[index])view.text=data[index]}
        val label="Сервер · ${data.first()}. Открыть список подключений."
        if(serverControl.contentDescription!=label)serverControl.contentDescription=label
    }
}
