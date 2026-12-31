package ai.aster.remote

import android.app.AlertDialog
import android.view.View
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class NoticeType(val title:String,val group:Int)
private fun typeOf(kind:String)=when(kind) {
    "PermissionRequested"->NoticeType("请求审批",2)
    "AgentQuestion"->NoticeType("Agent 提问",2)
    "WorkflowQuestion"->NoticeType("等待回答",2)
    "WorkflowFailed"->NoticeType("工作流失败",3)
    "TaskFailed"->NoticeType("执行失败",3)
    "TaskInterrupted"->NoticeType("任务中断",3)
    "FileWriteFailed"->NoticeType("写入失败",3)
    "TaskCompleted"->NoticeType("任务完成",0)
    "FileWriteCompleted"->NoticeType("文件已更新",0)
    "WorkflowCompleted"->NoticeType("工作流完成",0)
    "ArtifactCommented"->NoticeType("产物有新评论",4)
    else->NoticeType("会话动态",4)
}

internal fun noticeWaiting(item:JSONObject):Boolean =
    if(item.has("waiting")) item.optBoolean("waiting") else typeOf(item.getString("kind")).group==2

internal fun noticeResolved(item:JSONObject):Boolean =
    typeOf(item.getString("kind")).group==2 && item.has("waiting") && !item.optBoolean("waiting")

internal fun RemoteHost.operation(method:String,op:String,vararg args:Pair<String,Any>):JSONObject {
    val action=JSONObject().put("op",op)
    for ((name,value) in args) action.put(name,value)
    return call(method,"action" to action)
}

internal fun MainActivity.inbox(client:RemoteHost,initial:Int=0) {
    change("收件箱"){sessions(client)}
    var current=initial
    val mark=small(toolbar,"全部已读"){}
    val tabs=row(page)
    val list=stack()
    page.addView(list)
    val format=SimpleDateFormat("MM-dd  HH:mm",Locale.getDefault())
    var notices=JSONArray()
    var busy=false
    var refresh=false
    var limit=20
    // Keep this screen and generation alive while read receipts arrive. A user
    // can open a document before the preceding mark-as-read has returned.
    lateinit var refreshList:()->Unit
    fun toggle(seq:Long,seen:Boolean){
        load({client.call("set_notice","seq" to seq,"seen" to seen)}){refreshList()}
    }
    fun open(item:JSONObject){
        val back={inbox(client,current)}
        val ref=item.optString("reference","")
        val kind=item.getString("kind")
        fun navigate(){
            when {
                ref.isNotEmpty() && kind.startsWith("Workflow")->workflowDetail(client,ref,back)
                ref.isNotEmpty() && kind=="ArtifactCommented"->artifactDetail(client,ref,item.optInt("version"),back)
                else->thread(client,item.getString("session"),item.getString("title"))
            }
        }
        if(item.getBoolean("seen"))navigate() else load({
            client.call("set_notice","seq" to item.getLong("seq"),"seen" to true)
        }){navigate()}
    }
    fun render(){
        for(i in 0 until tabs.childCount){
            val tab=tabs.getChildAt(i) as android.widget.Button
            tab.isSelected=i==current
            tab.setTextColor(if(tab.isSelected)colors.tint else muted)
            tab.background=round(if(tab.isSelected)colors.soft else colors.background)
        }
        list.removeAllViews()
        var total=0
        var unread=0
        for(i in 0 until notices.length()){
            val item=notices.getJSONObject(i)
            val kind=typeOf(item.getString("kind"))
            val seen=item.getBoolean("seen")
            val waiting=noticeWaiting(item)
            val resolved=noticeResolved(item)
            if(!seen)unread++
            if((current==1 && seen) || (current==2 && !waiting) || (current==3 && kind.group!=3))continue
            total++
            if(total>limit)continue
            val block=card(list)
            val head=row(block)
            label(head,kind.title,14f).apply{
                setTextColor(when(kind.group){2->colors.warning;3->colors.danger;0->colors.good;else->colors.tint})
                flex()
            }
            if(resolved)label(head,"已解决",12f).apply{
                layoutParams=LinearLayout.LayoutParams(-2,-2)
            }
            label(head,format.format(Date(item.getLong("created")*1000)),12f).apply{
                layoutParams=LinearLayout.LayoutParams(-2,-2)
            }
            label(block,item.getString("title"),18f).apply{maxLines=2}
            val actions=row(block)
            label(actions,if(seen)"已读" else "●  未读",13f).apply{flex();if(!seen)setTextColor(colors.tint)}
            small(actions,if(seen)"标为未读" else "标为已读"){toggle(item.getLong("seq"),!seen)}
            small(actions,when(item.getString("kind")){
                "AgentQuestion","WorkflowQuestion"->"查看提问"
                "ArtifactCommented"->"查看评论"
                else->"查看"
            }){open(item)}
        }
        mark.isEnabled=unread>0
        mark.alpha=if(mark.isEnabled)1f else 0.5f
        if(total>limit)button(list,"显示更多  ·  $limit / $total"){limit+=20;render()}
        if(total==0)label(list,if(current==1)"都已读完" else "暂无通知",16f).apply{
            setPadding(0,dp(56),0,0)
            gravity=android.view.Gravity.CENTER
        }
    }
    for((index,name) in listOf("全部","未读","待办","异常").withIndex()){
        small(tabs,name){current=index;limit=20;render()}.apply{flex();setPadding(0,dp(6),0,dp(6))}
    }
    mark.setOnClickListener{
        if(notices.length()>0){
            val latest=notices.getJSONObject(0).getLong("seq")
            load({client.call("mark_read","through" to latest)}){refreshList()}
        }
    }
    refreshList=fun(){
        if(busy){refresh=true;return}
        busy=true
        load({client.call("inbox").getJSONArray("data")},{busy=false;report(it)}){
            busy=false
            notices=it
            render()
            if(refresh){refresh=false;refreshList()}
        }
    }
    poll(client,null){batch,first->
        if(first || (0 until batch.length()).any{typeOf(batch.getJSONObject(it).getString("kind")).title!="会话动态"})refreshList()
    }
}

internal fun MainActivity.workflowDetail(client:RemoteHost,id:String,back:()->Unit){
    change("运行记录",back)
    small(toolbar,"刷新"){workflowDetail(client,id,back)}
    load({client.operation("workflow","inspect","run" to id).getJSONObject("data")}){details->
        val run=details.getJSONObject("run")
        val box=card()
        label(box,run.getString("name"),19f)
        label(box,if(run.getBoolean("paused"))"已暂停" else stateName(run.getString("state")),14f).setTextColor(colors.tint)
        if(!run.isNull("question")){
            label(box,run.getString("question"),16f)
            if(!run.getBoolean("paused") && role!="viewer"){
                val answer=field(box,"输入回答")
                val node=run.getString("node")
                val submit=button(box,"提交回答",true){}
                submit.setOnClickListener{
                    val text=answer.text.toString().trim()
                    if(text.isBlank())return@setOnClickListener
                    submit.isEnabled=false
                    load({client.operation("workflow","answer","run" to id,"node" to node,"text" to text)},
                        {submit.isEnabled=true;report(it)}){back()}
                }
            }
        }
        if(!run.isNull("error"))label(box,run.getString("error")).setTextColor(colors.danger)
        val output=run.optString("output")
        if(output.isNotBlank())label(box,"").text=richText(output)
        val steps=details.getJSONArray("steps")
        if(steps.length()>0){
            val trace=card()
            label(trace,"执行轨迹",18f)
            for(i in 0 until steps.length()){
                val step=steps.getJSONObject(i)
                label(trace,step.getString("node")+"   ·   "+stateName(step.getString("state")),14f)
            }
        }
        button(dock,"关联会话"){thread(client,run.getString("session"),run.getString("name"))}
    }
}

private fun MainActivity.artifactDetail(client:RemoteHost,id:String,version:Int,back:()->Unit){
    change("产物评论",back)
    load({client.operation("artifact","read","id" to id,"version" to (version.takeIf{it>0}?:JSONObject.NULL))
        .getJSONObject("data")}){revision->
        val meta=revision.getJSONObject("artifact")
        val current=meta.getInt("version")
        val head=card()
        label(head,meta.getString("title"),19f)
        label(head,"版本 $current   ·   "+meta.getString("format"),14f).setTextColor(colors.tint)
        val content=revision.getString("content")
        val preview=label(head,"")
        preview.text=if(meta.getString("format")=="markdown")richText(content) else content.take(32768)
        val comments=revision.getJSONArray("comments")
        for(i in 0 until comments.length()){
            val item=comments.getJSONObject(i)
            val block=card()
            label(block,item.getString("author")+"   ·   "+item.getString("anchor"),14f)
            label(block,item.getString("body"))
            val done=item.getBoolean("resolved")
            if(role!="viewer"){
                button(block,if(done)"重新打开" else "标为已解决"){
                    load({client.operation("artifact","resolve","comment" to item.getString("id"),"resolved" to !done)}){
                        artifactDetail(client,id,current,back)
                    }
                }
            } else label(block,if(done)"已解决" else "待处理",13f)
        }
        if(role!="viewer")button(dock,"添加批注",true){
            promptDialog("版本 $current","输入评论"){text->
                load({client.operation("artifact","comment","id" to id,"version" to current,"anchor" to "","body" to text)}){
                    artifactDetail(client,id,current,back)
                }
            }
        }
    }
}
