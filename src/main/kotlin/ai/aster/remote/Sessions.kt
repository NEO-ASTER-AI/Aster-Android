package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import org.json.JSONArray
import org.json.JSONObject

private data class Board(val info:JSONObject,val cards:List<JSONObject>,val trash:JSONArray)
internal fun MainActivity.sessions(client:RemoteHost){
    change("工作区"){connection()}
    small(toolbar,"刷新"){sessions(client)}
    val host=card()
    val title=row(host)
    label(title,client.addressLabel,18f).apply{ flex();maxLines=1 }
    val detail=label(host,"同步中…",14f)
    load({
        val info=client.call("status").getJSONObject("data")
        val board=client.call("board").getJSONArray("data")
        val trash=client.call("trash").getJSONArray("data")
        Board(info,List(board.length()){board.getJSONObject(it)},trash)
    }){ board->
        role=board.info.optString("role","viewer")
        val agents=board.info.getJSONArray("agents")
        val names=List(agents.length()){agents.getString(it)}
        val active=board.cards.filterNot{it.getJSONObject("session").getBoolean("archived")}
        val pending=active.sumOf{it.optLong("pending")}
        val running=active.count{it.optString("state")=="running"}
        detail.text="${names.size} 个 Agent    ·    ${roleName(role)}"
        label(title,"在线",13f).apply {
            setTextColor(colors.good)
            layoutParams=LinearLayout.LayoutParams(-2,-2)
        }
        val counts=row(host)
        for((value,caption) in listOf(active.size.toString() to "活跃会话","$running" to "执行中","$pending" to "待审批")){
            val metric=stack()
            counts.addView(metric)
            metric.flex()
            label(metric,value,23f).apply { setTextColor(if(caption=="待审批" && pending>0) colors.warning else colors.tint);setPadding(0,dp(8),0,0) }
            label(metric,caption,13f).setPadding(0,0,0,0)
        }
        if(role!="viewer") button(dock,"新建会话",true){createSession(client,names)}
        val search=row(page)
        search.setPadding(0,dp(12),0,dp(4))
        val query=field(search,"搜索标题、Agent 或最近的任务").apply {setSingleLine();flex()}
        val filters=row(page).apply {setPadding(0,dp(6),0,dp(6))}
        val cards=stack()
        page.addView(cards)
        var tab=0
        val tabs=listOf("会话","归档","回收站")
        fun render(){
            val q=query.text.toString().trim()
            cards.removeAllViews()
            for(i in 0 until filters.childCount){
                val b=filters.getChildAt(i) as android.widget.Button
                b.background=round(if(i==tab) colors.soft else colors.background)
                b.setTextColor(if(i==tab) colors.tint else muted)
                b.isSelected=i==tab
            }
            if(tab==2){
                for(i in 0 until board.trash.length()){
                    val item=board.trash.getJSONObject(i)
                    if(!item.getString("title").contains(q,true)) continue
                    val group=card(cards)
                    label(group,item.getString("title"),18f)
                    label(group,item.getString("agent"),14f)
                    if(role!="viewer") button(group,"还原"){
                        load({client.call("restore","session" to item.getString("id"))}){sessions(client)}
                    }
                }
            }else{
                for(item in board.cards){
                    val session=item.getJSONObject("session")
                    val archived=session.getBoolean("archived")
                    if((tab==1)!=archived) continue
                    val id=session.getString("id")
                    val agent=session.getString("agent")
                    val name=session.getString("title")
                    val prompt=item.optString("preview")
                    if(!("$name $agent $prompt").contains(q,true))continue
                    val group=card(cards)
                    val head=row(group)
                    label(head,name,18f).apply{
                        flex()
                        maxLines=2
                        setTextIsSelectable(false)
                    }
                    val state=when{
                        item.optInt("pending")>0->"待审批"
                        item.optBoolean("paused")->"队列暂停"
                        else->stateName(item.optString("state"))
                    }
                    label(head,state,13f).apply{
                        setTextColor(when(state){"待审批"->colors.warning;"已完成"->colors.good;"失败"->colors.danger;else->colors.tint})
                        layoutParams=LinearLayout.LayoutParams(-2,-2)
                    }
                    if(prompt.isNotBlank())label(group,prompt,15f).apply{
                        maxLines=2
                        ellipsize=android.text.TextUtils.TruncateAt.END
                        setTextColor(muted)
                    }
                    val foot=row(group)
                    label(foot,"$agent  ·  ${item.optInt("turns")} 轮",13f).flex()
                    if(!archived){
                        small(foot,"打开会话"){thread(client,id,name)}
                        group.setOnClickListener{thread(client,id,name)}
                    }
                    if(role!="viewer") small(foot,"更多"){manageSession(client,session,names)}
                }
            }
            if(cards.childCount==0)label(cards,when{
                q.isNotEmpty()->"没有匹配的会话"
                tab==1->"暂无已归档会话"
                tab==2->"回收站为空"
                else->"还没有会话，选择一个 Agent 开始工作。"
            },14f).apply{ gravity=Gravity.CENTER;setPadding(0,dp(42),0,0) }
        }
        tabs.forEachIndexed{i,text->small(filters,text){tab=i; render()}.flex()}
        query.observe{render()}
        render()
    }
}

internal fun MainActivity.promptDialog(title:String,hint:String,initial:String="",accept:(String)->Unit){
    val body=stack().apply{setPadding(dp(22),0,dp(22),0)}
    val entry=field(body,hint).apply{ setText(initial); setSelection(initial.length) }
    AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton("取消",null)
        .setPositiveButton("确定"){_,_->entry.text.toString().trim().takeIf { it.isNotEmpty() }?.let(accept)}.show()
}

private fun MainActivity.createSession(client:RemoteHost,names:List<String>,parent:JSONObject?=null){
    val body=stack().apply{setPadding(dp(22),dp(4),dp(22),0)}
    label(body,"Agent",14f)
    val agent=Spinner(this)
    agent.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,names)
    body.addView(agent,LinearLayout.LayoutParams(-1,dp(48)))
    val title=field(body,"会话标题")
    val prompt=if(parent!=null)field(body,"交给子代理的任务")else null
    AlertDialog.Builder(this).setTitle(if(parent==null)"新建会话" else "启动子代理").setView(body)
        .setNegativeButton("取消",null).setPositiveButton("创建"){_,_->
            val value=title.text.toString().trim()
            val selected=agent.selectedItem?.toString() ?: return@setPositiveButton
            val task=prompt?.text?.toString()?.trim()
            if(value.isBlank() || (parent!=null && task.isNullOrBlank())){
                status.text="请输入标题和任务内容"
                return@setPositiveButton
            }
            load({
                (if(parent==null)client.call("create","title" to value,"agent" to selected)
                else client.call("branch","session" to parent.getString("id"),"kind" to "subagent","agent" to selected,
                    "title" to value,"prompt" to task!!)).getJSONObject("data")
            }){thread(client,it.getString("id"),value)}
        }.show()
}

private fun MainActivity.manageSession(client:RemoteHost,item:JSONObject,names:List<String>){
    val name=item.getString("title")
    val id=item.getString("id")
    val archived=item.getBoolean("archived")
    val options=if(archived)arrayOf("恢复会话","移入回收站")else arrayOf("重命名","复制分支","启动子代理","归档会话","移入回收站")
    AlertDialog.Builder(this).setTitle(name).setItems(options){_,index->
        when(options[index]){
            "移入回收站"->AlertDialog.Builder(this).setTitle("将此会话移入回收站？").setMessage(name)
                .setNegativeButton("取消",null).setPositiveButton("移入"){_,_->
                    load({client.call("delete","session" to id)}){client.drafts.remove(id);sessions(client)}
                }.show()
            "重命名"->promptDialog("重命名","标题",name){value->
                load({client.call("rename","session" to id,"title" to value)}){sessions(client)}
            }
            "复制分支"->promptDialog("复制分支","分支标题","$name · 分支"){value->
                load({client.call("fork","session" to id,"title" to value).getJSONObject("data")}){thread(client,it.getString("id"),value)}
            }
            "启动子代理"->createSession(client,names,item)
            else->load({client.call("archive","session" to id,"archived" to !archived)}){sessions(client)}
        }
    }.show()
}
