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

private data class Board(
    val info:JSONObject,
    val cards:List<JSONObject>,
    val trash:JSONArray,
    val unread:Int,
)
private fun RemoteHost.snapshot():Board{
    val status=call("status").getJSONObject("data")
    val board=call("board").getJSONArray("data")
    val trash=call("trash").getJSONArray("data")
    val inbox=call("inbox").getJSONArray("data")
    return Board(status,List(board.length()){board.getJSONObject(it)},trash,
        (0 until inbox.length()).count{!inbox.getJSONObject(it).getBoolean("seen")})
}

internal fun MainActivity.summary(): LinearLayout {
    val base=android.widget.FrameLayout(this)
    page.addView(base,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(12)})
    base.addView(AsterBanner(this,true),android.widget.FrameLayout.LayoutParams(-1,-1))
    return stack().apply{
        setPadding(dp(18),dp(11),dp(18),dp(16))
        base.addView(this,android.widget.FrameLayout.LayoutParams(-1,-2))
    }
}

internal fun MainActivity.metric(parent:LinearLayout,value:String,caption:String,attention:Boolean=false) {
    val section=stack()
    parent.addView(section)
    section.flex()
    label(section,value,if(value.length>7)16f else 22f).apply {
        setTextColor(if(attention) 0xffffcd82.toInt() else android.graphics.Color.WHITE)
        setPadding(0,dp(8),0,0)
    }
    label(section,caption,13f).apply{setTextColor(0xffc7d5ee.toInt());setPadding(0,0,0,0)}
}

internal fun MainActivity.sessions(client:RemoteHost){
    change("工作区"){connection()}
    val refresh=small(toolbar,"刷新"){sessions(client)}
    val host=summary()
    label(host,client.addressLabel,18f).apply{
        maxLines=1
        ellipsize=android.text.TextUtils.TruncateAt.END
        setPadding(0,dp(6),dp(65),dp(2))
        setTextColor(android.graphics.Color.WHITE)
    }
    val detail=label(host,"正在连接…",13f).apply{
        setTextColor(0xff79f4d9.toInt())
        setPadding(0,dp(3),dp(61),dp(3))
    }
    val counts=row(host)
    val actions=row(page).apply{setPadding(0,dp(12),0,0)}
    val notices=small(actions,"收件箱"){inbox(client)}.apply{flex()}
    small(actions,"Agent 管理"){agentDirectory(client)}.apply{flex(7)}
    small(actions,"模型用量"){usage(client)}.apply{flex(7)}
    for(i in 0 until actions.childCount)actions.getChildAt(i).setPadding(dp(3),dp(6),dp(3),dp(6))
    val search=row(page)
    search.setPadding(0,dp(12),0,dp(4))
    val query=field(search,"搜索标题、Agent 或最近的任务").apply {setSingleLine();flex()}
    val filters=row(page).apply {setPadding(0,dp(6),0,dp(2))}
    val cards=stack()
    page.addView(cards)
    var model:Board?=null
    var tab=0
    var limit=25
    val tabs=listOf("会话","待处理","归档","回收站")
    fun render(){
        val board=model?:return
        val agents=board.info.getJSONArray("agents")
        val names=List(agents.length()){agents.getString(it)}
        val paused=agentProfiles(board.info).filter{it.state?.enabled==false}.map{it.name}.toSet()
        val q=query.text.toString().trim()
        cards.removeAllViews()
        for(i in 0 until filters.childCount){
            val b=filters.getChildAt(i) as android.widget.Button
            b.background=round(if(i==tab) colors.soft else colors.background)
            b.setTextColor(if(i==tab) colors.tint else muted)
            b.isSelected=i==tab
        }
        var total=0
        if(tab==3){
            for(i in 0 until board.trash.length()){
                val item=board.trash.getJSONObject(i)
                if(!item.getString("title").contains(q,true))continue
                if(++total>limit)continue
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
                if((tab==2)!=archived)continue
                if(tab==1 && item.optInt("pending")+item.optInt("questions")==0)continue
                val id=session.getString("id")
                val agent=session.getString("agent")
                val name=session.getString("title")
                val prompt=item.optString("preview")
                if(!("$name $agent $prompt").contains(q,true))continue
                if(++total>limit)continue
                val pinned=item.optBoolean("pinned")
                val group=card(cards)
                val head=row(group)
                label(head,name,18f).apply{
                    flex()
                    maxLines=2
                    setTextIsSelectable(false)
                }
                val state=when{
                    item.optInt("pending")>0->"待审批"
                    item.optInt("questions")>0->"等待回答"
                    item.optBoolean("paused")->"队列暂停"
                    agent in paused && item.optLong("queued")>0 && item.optString("state")!="running"->"Agent 已暂停"
                    else->stateName(item.optString("state"))
                }
                label(head,"●  $state",13f).apply{
                    setTextColor(when(state){"待审批","等待回答"->colors.warning;"已完成"->colors.good;"失败"->colors.danger;else->colors.tint})
                    layoutParams=LinearLayout.LayoutParams(-2,-2)
                }
                if(prompt.isNotBlank())label(group,prompt,15f).apply{
                    maxLines=2
                    ellipsize=android.text.TextUtils.TruncateAt.END
                    setTextColor(muted)
                }
                val foot=row(group)
                label(foot,(if(pinned)"已置顶  ·  " else "")+"$agent  ·  ${item.optInt("turns")} 轮",13f).apply{
                    flex()
                    if(pinned)setTextColor(colors.tint)
                }
                if(!archived){
                    small(foot,"打开会话"){thread(client,id,name)}
                    group.setOnClickListener{thread(client,id,name)}
                }
                if(role!="viewer") small(foot,"更多"){manageSession(client,session,names,pinned,item.optBoolean("paused"))}
                if(!item.isNull("question_run"))button(group,"查看提问"){
                    workflowDetail(client,item.getString("question_run")){sessions(client)}
                }
            }
        }
        if(total>limit) button(cards,"显示更多  ·  $limit / $total"){limit+=25;render()}
        if(cards.childCount==0)label(cards,when{
            q.isNotEmpty()->"没有匹配的会话"
            tab==1->"没有待审批或待回答的会话"
            tab==2->"暂无已归档会话"
            tab==3->"回收站为空"
            else->"还没有会话，选择一个 Agent 开始工作。"
        },14f).apply{gravity=Gravity.CENTER;setPadding(0,dp(42),0,0)}
    }
    tabs.forEachIndexed{i,text->small(filters,text){tab=i;limit=25;render()}.apply{
        setPadding(dp(2),dp(6),dp(2),dp(6))
        flex()
    }}
    query.observe{limit=25;render()}
    var loading=false
    var dirty=false
    fun update(){
        if(loading){dirty=true;return}
        loading=true
        load({client.snapshot()},{error->
            loading=false
            detail.text="未能同步  ·  请重试"
            report(error)
        }){board->
            loading=false
            model=board
            status.text=""
            role=board.info.optString("role","viewer")
            val agents=board.info.getJSONArray("agents")
            val names=List(agents.length()){agents.getString(it)}
            val active=board.cards.filterNot{it.getJSONObject("session").getBoolean("archived")}
            val pending=active.sumOf{it.optLong("pending")+it.optLong("questions")}
            val running=active.count{it.optString("state")=="running"}
            detail.text="在线   ·   ${names.size} 个 Agent   ·   ${roleName(role)}"
            notices.text=if(board.unread==0)"收件箱" else "收件箱  ·  ${board.unread}"
            counts.removeAllViews()
            metric(counts,active.size.toString(),"活跃会话")
            metric(counts,"$running","执行中")
            metric(counts,"$pending","待处理",pending>0)
            dock.removeAllViews()
            if(role!="viewer" && names.isNotEmpty())button(dock,"新建会话",true){createSession(client,names)}
            render()
            if(dirty){dirty=false;update()}
        }
    }
    refresh.setOnClickListener{update()}
    poll(client,null){batch,first->
        if(first || (0 until batch.length()).any{
            batch.getJSONObject(it).optString("kind") !in listOf("MessageDelta","TerminalOutput")
        })update()
    }
}

internal fun MainActivity.promptDialog(title:String,hint:String,initial:String="",accept:(String)->Unit){
    val body=stack().apply{setPadding(dp(22),0,dp(22),0)}
    val entry=field(body,hint).apply{ setText(initial); setSelection(initial.length) }
    AlertDialog.Builder(this).setTitle(title).setView(body).setNegativeButton("取消",null)
        .setPositiveButton("确定"){_,_->entry.text.toString().trim().takeIf { it.isNotEmpty() }?.let(accept)}.show()
}

internal fun MainActivity.createSession(client:RemoteHost,names:List<String>,parent:JSONObject?=null,mode:String="启动子代理"){
    val kind=when(mode){"任务交接"->"handoff";"侧边会话"->"side";else->"subagent"}
    val body=stack().apply{setPadding(dp(22),dp(4),dp(22),0)}
    label(body,"Agent",14f)
    val agent=Spinner(this)
    agent.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,names)
    body.addView(agent,LinearLayout.LayoutParams(-1,dp(48)))
    val title=field(body,"会话标题")
    if(parent!=null && kind!="subagent")label(body,"新会话会复制已完成的对话，请确认所选 Agent 有权访问。",14f)
    val prompt=if(parent!=null)field(body,if(kind=="subagent")"交给子代理的任务" else "开始任务（可选）")else null
    AlertDialog.Builder(this).setTitle(if(parent==null)"新建会话" else mode).setView(body)
        .setNegativeButton("取消",null).setPositiveButton("创建"){_,_->
            val value=title.text.toString().trim()
            val selected=agent.selectedItem?.toString() ?: return@setPositiveButton
            val task=prompt?.text?.toString()?.trim()
            if(value.isBlank() || (parent!=null && kind=="subagent" && task.isNullOrBlank())){
                status.text="请输入标题和任务内容"
                return@setPositiveButton
            }
            load({
                (if(parent==null)client.call("create","title" to value,"agent" to selected)
                else client.call("branch","session" to parent.getString("id"),"kind" to kind,"agent" to selected,
                    "title" to value,"prompt" to (task?.takeIf{it.isNotEmpty()}?:JSONObject.NULL))).getJSONObject("data")
            }){thread(client,it.getString("id"),value)}
        }.show()
}

private fun MainActivity.manageSession(client:RemoteHost,item:JSONObject,names:List<String>,pinned:Boolean,paused:Boolean){
    val name=item.getString("title")
    val id=item.getString("id")
    val archived=item.getBoolean("archived")
    val options=if(archived)arrayOf("恢复会话","移入回收站")else arrayOf(
        if(pinned)"取消置顶" else "置顶会话",if(paused)"恢复队列" else "暂停队列",
        "重命名","复制分支","启动子代理","任务交接","侧边会话","归档会话","移入回收站")
    AlertDialog.Builder(this).setTitle(name).setItems(options){_,index->
        when(options[index]){
            "置顶会话","取消置顶"->load({client.call("pin","session" to id,"pinned" to !pinned)}){sessions(client)}
            "暂停队列","恢复队列"->load({client.call("pause_queue","session" to id,"paused" to !paused)}){sessions(client)}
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
            "启动子代理","任务交接","侧边会话"->createSession(client,names,item,options[index])
            else->load({client.call("archive","session" to id,"archived" to !archived)}){sessions(client)}
        }
    }.show()
}
