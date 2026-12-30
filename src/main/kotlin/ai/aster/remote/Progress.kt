package ai.aster.remote

import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.json.JSONObject

/** Only display the bounded Server projection. Never parse raw tool or approval events. */
internal data class ProgressEntry(val text:String,val state:String,val meta:String="")
internal class TurnProgress(raw:JSONObject){
    private fun JSONObject.entries(key:String,limit:Int,entry:(JSONObject)->ProgressEntry):List<ProgressEntry>{
        val items=optJSONArray(key)?:return emptyList()
        return (0 until minOf(items.length(),limit)).mapNotNull{items.optJSONObject(it)?.let(entry)}
    }
    val plan=raw.entries("plan",64){
        val priority=when(it.optString("priority")){
            "high"->"高优先级"
            "medium"->"中优先级"
            "low"->"低优先级"
            else->""
        }
        ProgressEntry(it.optString("text"),it.optString("state"),priority)
    }
    val tools=raw.entries("tools",32){
        val label=when(it.optString("kind")){
            "read"->"读取文件"
            "exec"->"执行命令"
            "edit"->"修改文件"
            "search"->"搜索"
            "fetch"->"获取资源"
            "mcp"->"MCP 工具"
            "agent"->"协作任务"
            "plan"->"更新计划"
            else->"工具调用"
        }
        val start=it.optLong("started",-1L)
        val end=it.optLong("updated",-1L)
        val state=it.optString("state")
        val elapsed=if(start>=0 && end>=start && state in listOf("completed","cancelled","failed","declined")){
            if(end==start)"< 1 秒" else "${end-start} 秒"
        }else ""
        val name=if(it.isNull("name"))"" else it.optString("name")
        ProgressEntry(label,state,listOf(name,elapsed).filter(String::isNotBlank).joinToString("  ·  "))
    }
    val moreSteps=raw.optBoolean("more_steps")
    val moreTools=raw.optBoolean("more_tools")
    val completed=plan.count{it.state=="completed"}
    val summary=listOfNotNull(
        if(plan.isNotEmpty())"计划  $completed / ${plan.size}"+(if(moreSteps)"+" else "") else null,
        if(tools.isNotEmpty())"工具  ${tools.size}"+(if(moreTools)"+" else "") else null
    ).joinToString("    ·    ")
    val highlight:ProgressEntry?=run{
        val all=plan+tools.asReversed()
        all.filter{it.state!="completed"}.minByOrNull{
            when(it.state){"failed"->0;"running"->1;"declined"->2;"pending"->4;"cancelled"->5;else->3}
        }
    }
}

private fun MainActivity.progressStyle(state:String)=when(state){
    "pending"->"待开始" to muted
    "running"->"进行中" to colors.tint
    "completed"->"已完成" to colors.good
    "failed"->"失败" to colors.danger
    "declined"->"已拒绝" to colors.warning
    "cancelled"->"已取消" to muted
    else->"未确认" to colors.warning
}

private fun MainActivity.entry(parent:LinearLayout,step:ProgressEntry,ordinal:Int?=null){
    val line=row(parent)
    val (caption,tone)=progressStyle(step.state)
    if(ordinal!=null){
        label(line,ordinal.toString().padStart(2,'0'),12f).apply{
            layoutParams=LinearLayout.LayoutParams(dp(30),-2)
            setTextColor(tone)
            setTypeface(Typeface.MONOSPACE,Typeface.BOLD)
            gravity=Gravity.CENTER
            setTextIsSelectable(false)
            background=round(colors.surface,12)
        }
    }
    val copy=stack()
    line.addView(copy)
    copy.flex(if(ordinal==null)0 else 9)
    label(copy,step.text,15f).apply{ setPadding(0,dp(6),dp(4),0) }
    if(step.meta.isNotEmpty())label(copy,step.meta,12f).apply{setPadding(0,0,0,dp(6))}
    label(line,caption,12f).apply{
        layoutParams=LinearLayout.LayoutParams(-2,-2)
        setTextColor(tone)
    }
}

internal fun MainActivity.progress(parent:LinearLayout,turn:JSONObject,expanded:MutableSet<String>){
    val data=turn.optJSONObject("progress")?.let(::TurnProgress)?:return
    if(data.summary.isBlank())return
    val key=turn.getString("id")
    val panel=stack().apply{
        background=round(colors.field,14)
        setPadding(dp(12),dp(8),dp(12),dp(10))
    }
    parent.addView(panel,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7);bottomMargin=dp(5)})
    val header=row(panel)
    label(header,data.summary,14f).apply{
        setTypeface(typeface,Typeface.BOLD)
        setTextColor(navy)
        flex()
    }
    lateinit var toggle:android.widget.Button
    if(data.plan.isNotEmpty()){
        val segments=row(panel)
        segments.setPadding(0,dp(7),0,dp(5))
        val gap=if(data.plan.size>24)0 else if(data.plan.size>12)1 else 3
        data.plan.forEachIndexed{i,step->
            val color=if(step.state=="pending")colors.edge else progressStyle(step.state).second
            segments.addView(View(this).apply{background=round(color,3)},
                LinearLayout.LayoutParams(0,dp(5),1f).apply{if(i>0)marginStart=dp(gap)})
        }
    }
    val content=stack()
    panel.addView(content)
    fun draw(){
        val open=key in expanded
        toggle.text=if(open)"收起" else "展开"
        toggle.contentDescription=if(open)"收起执行进度" else "展开执行进度"
        content.removeAllViews()
        if(!open){
            data.highlight?.let{entry(content,it.copy(meta=""))}
            return
        }
        fun title(text:String){
            label(content,text,13f).apply{
                setPadding(0,dp(12),0,dp(3))
                setTextColor(colors.tint)
                setTypeface(typeface,Typeface.BOLD)
            }
        }
        if(data.plan.isNotEmpty()){
            title(if(data.moreSteps)"执行计划  ·  前 64 步" else "执行计划")
            data.plan.forEachIndexed{i,step->entry(content,step,i+1)}
        }
        if(data.tools.isNotEmpty()){
            title(if(data.moreTools)"工具记录  ·  最近 32 项" else "工具记录")
            data.tools.forEach{entry(content,it)}
        }
    }
    toggle=small(header,"展开"){if(!expanded.add(key))expanded.remove(key);draw()}
    draw()
}
