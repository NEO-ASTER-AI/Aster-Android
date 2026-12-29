package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.min

private fun digits(value:Long)=NumberFormat.getIntegerInstance(Locale.getDefault()).format(value)
private fun cost(value:Double?)=when{
    value==null || !value.isFinite()->"未完整上报"
    value>0.0 && value<0.0001->"低于 USD 0.0001"
    else->String.format(Locale.ROOT,"USD %.4f",value)
}
private fun JSONArray.sum(field:String)=(0 until length()).sumOf{getJSONObject(it).getLong(field)}
private fun JSONArray.fee():Double?{
    var amount=0.0
    for(i in 0 until length()){
        val row=getJSONObject(i)
        if(row.isNull("cost_usd"))return null
        amount+=row.getDouble("cost_usd")
    }
    return amount
}

private class Bars(activity:MainActivity,private val days:JSONArray,private val choose:(Int)->Unit):View(activity) {
    private val colors=activity.colors
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val max=(0 until days.length()).maxOfOrNull{n->
        val row=days.getJSONObject(n)
        row.getDouble("input")+row.getDouble("output")
    }?.coerceAtLeast(1.0)?:1.0
    var selected=days.length()-1
        set(value){ field=value;invalidate() }
    private var touch=selected
    init{
        contentDescription="每日 Token，蓝色为输入，绿色为输出"
        isClickable=true
    }
    override fun onDraw(canvas:Canvas){
        val step=width.toFloat()/days.length()
        val bar=min(step*.62f,38*resources.displayMetrics.density)
        for(i in 0..3){
            paint.color=colors.edge
            canvas.drawLine(0f,height*i/3f,width.toFloat(),height*i/3f,paint)
        }
        for(i in 0 until days.length()){
            if(i==selected){
                paint.color=colors.soft
                canvas.drawRoundRect(i*step,0f,(i+1)*step,height.toFloat(),6f,6f,paint)
            }
            val row=days.getJSONObject(i)
            val x=i*step+(step-bar)*.5f
            val y=height*(1-row.getDouble("input")/max).toFloat()
            val top=y-height*(row.getDouble("output")/max).toFloat()
            paint.color=colors.accent
            if(y<height)canvas.drawRect(x,y,x+bar,height.toFloat(),paint)
            paint.color=colors.good
            if(top<y)canvas.drawRect(x,top,x+bar,y,paint)
        }
    }
    override fun onTouchEvent(event:MotionEvent):Boolean{
        when(event.actionMasked){
            MotionEvent.ACTION_UP->{
                touch=(event.x*days.length()/width.coerceAtLeast(1)).toInt().coerceIn(0,days.length()-1)
                performClick()
            }
            MotionEvent.ACTION_CANCEL->return false
        }
        return true
    }
    override fun performClick():Boolean{
        super.performClick()
        choose(touch)
        return true
    }
}

private fun MainActivity.chart(data:JSONArray){
    val block=card()
    label(block,"每日用量",18f)
    val controls=LinearLayout(this).apply{gravity=android.view.Gravity.CENTER_VERTICAL}
    var selected=data.length()-1
    val prev=small(controls,"前一天"){}
    val date=label(controls,"",14f).apply{gravity=android.view.Gravity.CENTER;flex()}
    val next=small(controls,"后一天"){}
    val summary=stack()
    val legend=row(summary)
    val input=label(legend,"",14f).apply{flex();setTextColor(colors.tint)}
    val output=label(legend,"",14f).apply{flex();setTextColor(colors.good)}
    val info=label(summary,"",13f)
    lateinit var bars:Bars
    fun choose(index:Int){
        selected=index.coerceIn(0,data.length()-1)
        bars.selected=selected
        val row=data.getJSONObject(selected)
        date.text=row.getString("date")
        input.text="输入  "+digits(row.getLong("input"))
        output.text="输出  "+digits(row.getLong("output"))
        prev.isEnabled=selected>0
        next.isEnabled=selected<data.length()-1
        for(b in listOf(prev,next))b.alpha=if(b.isEnabled)1f else .45f
        info.text=if(row.getInt("turns")==0)"当天没有上报记录" else
            "缓存 "+digits(row.getLong("cached"))+"   ·   "+cost(if(row.isNull("cost_usd"))null else row.getDouble("cost_usd"))
    }
    bars=Bars(this,data,::choose)
    block.addView(bars,LinearLayout.LayoutParams(-1,dp(110)).apply{topMargin=dp(6);bottomMargin=dp(10)})
    block.addView(controls,LinearLayout.LayoutParams(-1,-2))
    block.addView(summary)
    prev.setOnClickListener{choose(selected-1)}
    next.setOnClickListener{choose(selected+1)}
    choose(selected)
}

internal fun MainActivity.usage(client:RemoteHost,days:Int=7,scope:JSONObject?=null){
    change("模型用量"){sessions(client)}
    small(toolbar,"刷新"){usage(client,days,scope)}
    val tabs=row(page)
    for((n,title) in listOf(7 to "7 天",30 to "30 天",90 to "90 天",0 to "累计")){
        small(tabs,title){usage(client,n,scope)}.apply{
            isSelected=n==days
            background=round(if(isSelected)colors.soft else colors.background)
            setTextColor(if(isSelected)colors.tint else muted)
            setPadding(0,dp(6),0,dp(6))
            flex()
        }
    }
    button(page,(scope?.getString("title")?:"全部会话")+"   ▾"){
        load({client.call("sessions").getJSONArray("data")}){items->
            val options=Array(items.length()+1){if(it==0)"全部会话" else items.getJSONObject(it-1).getString("title")}
            AlertDialog.Builder(this).setTitle("选择会话").setItems(options){_,i->
                usage(client,days,if(i==0)null else items.getJSONObject(i-1))
            }.show()
        }
    }
    load({
        val id=scope?.getString("id")?:JSONObject.NULL
        if(days==0)Pair(client.call("usage","session" to id).getJSONArray("data"),JSONArray())
        else client.call("usage_report","session" to id,"days" to days).getJSONObject("data").let{
            Pair(it.getJSONArray("rows"),it.getJSONArray("timeline"))
        }
    }){(rows,series)->
        if(rows.length()==0){
            val empty=card()
            label(empty,"暂无用量记录",18f)
            label(empty,"仅显示 Agent 已上报的用量。可以切换会话或日期范围。",14f)
        } else {
            val head=summary()
            label(head,"Token 用量",18f).setTextColor(android.graphics.Color.WHITE)
            label(head,cost(rows.fee()),13f).setTextColor(0xff79f4d9.toInt())
            val line=row(head)
            for((field,title) in listOf("input" to "输入","output" to "输出","cached" to "缓存读取")){
                metric(line,digits(rows.sum(field)),title)
            }
            label(page,"按 UTC 自然日汇总，缓存读取已计入输入。",13f)
            if(series.length()>0) chart(series)
            for(i in 0 until rows.length()){
                val item=rows.getJSONObject(i)
                val block=card()
                label(block,item.optString("model").ifEmpty{"未报告模型"},18f)
                label(block,listOf(item.getString("provider"),item.getString("agent")).filter{it.isNotEmpty()}.joinToString("   /   "),14f)
                label(block,"输入 "+digits(item.getLong("input"))+"   ·   输出 "+digits(item.getLong("output")))
                label(block,digits(item.getLong("turns"))+" 轮   ·   "+cost(if(item.isNull("cost_usd"))null else item.getDouble("cost_usd")),14f)
            }
        }
    }
}
