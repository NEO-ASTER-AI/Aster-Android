package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Color
import android.text.TextUtils
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

internal data class AgentState(
    val revision:Long, val enabled:Boolean, val concurrency:Int?, val workers:Int,
    val active:List<String>, val queued:Long, val cancelling:Long, val approvals:Long, val sessions:Long,
) {
    val capacity:Int get()=minOf(concurrency?:workers,workers)
    val status:String get()=when {
        cancelling>0->"停止中"
        !enabled && active.isNotEmpty()->"等待收尾"
        !enabled->"已暂停"
        approvals>0->"待审批"
        active.isNotEmpty()->"执行中"
        queued>0->"排队中"
        else->"就绪"
    }
}

internal data class AgentProfile(
    val name:String,val protocol:String,val discovered:Boolean,val model:String,val provider:String,
    val state:AgentState?
)

internal fun agentProfiles(info:JSONObject):List<AgentProfile> {
    val rows=info.optJSONArray("agent_details")?:JSONArray()
    val agents=info.optJSONArray("agents")?:JSONArray()
    val profiles=List(rows.length()){index->
        val row=rows.getJSONObject(index)
        val state=row.optJSONObject("runtime")?.let{s->
            val active=s.getJSONArray("active")
            AgentState(s.getLong("revision"),s.getBoolean("enabled"),
                if(s.isNull("concurrency"))null else s.getInt("concurrency"),
                s.getInt("workers").also{require(it in 1..64)},
                List(active.length()){active.getString(it)},s.getLong("queued"),s.getLong("cancelling"),
                s.getLong("approvals"),s.getLong("sessions"))
        }
        AgentProfile(row.getString("name"),row.getString("protocol"),row.optBoolean("discovered"),
            row.optString("model"),row.optString("provider"),state)
    }
    return profiles.ifEmpty{List(agents.length()){AgentProfile(agents.getString(it),"",false,"","",null)}}
}

// The dialog keeps its original snapshot. Never substitute task IDs read from
// a later refresh when sending an interrupt request.
internal fun RemoteHost.controlAgent(profile:AgentProfile,op:String,limit:Int?=null) {
    val state=requireNotNull(profile.state)
    val action=JSONObject().put("op",op)
    when(op) {
        "stop","restart"->action.put("active",JSONArray(state.active))
        "limit"->action.put("concurrency",limit?:JSONObject.NULL)
        "resume","drain"->Unit
        else->error("Unknown scheduling operation")
    }
    call("control_agent","agent" to profile.name,"revision" to state.revision,"action" to action)
}

private fun MainActivity.agentMetric(container:LinearLayout,caption:String,value:String,highlight:Boolean=false){
    val metric=stack()
    container.addView(metric)
    metric.flex()
    label(metric,caption,13f).setPadding(0,dp(6),0,0)
    label(metric,value,18f).apply{
        if(highlight)setTextColor(colors.tint)
        setPadding(0,0,0,dp(6))
    }
}

internal fun MainActivity.agentDirectory(client:RemoteHost) {
    change("Agent 管理"){sessions(client)}
    val reload=small(toolbar,"刷新"){}
    val banner=summary()
    label(banner,client.addressLabel,18f).apply{
        maxLines=1
        ellipsize=TextUtils.TruncateAt.END
        setPadding(0,dp(6),dp(60),0)
        setTextColor(Color.WHITE)
    }
    val summary=label(banner,"正在读取运行状态…",13f).apply{
        setTextColor(0xff79f4d9.toInt())
        setPadding(0,dp(4),dp(55),0)
    }
    val counts=row(banner)
    val query=field(page,"筛选名称、协议或模型").apply{setSingleLine()}
    val cards=stack()
    page.addView(cards)
    var profiles=emptyList<AgentProfile>()
    var projects=emptyList<HostProject>()
    var syncing=false
    var dirty=false
    var sending=false
    var limit=20
    lateinit var refresh:()->Unit
    lateinit var render:()->Unit

    fun apply(profile:AgentProfile,op:String,cap:Int?=null) {
        if(sending)return
        val current=profiles.find{it.name==profile.name}?.state
        if(current==null || current.revision!=profile.state?.revision ||
            (op in listOf("stop","restart") && current.active!=profile.state.active)) {
            status.text="任务或设置已变化，请核对后重试"
            refresh()
            return
        }
        sending=true
        status.text=""
        render()
        load({client.controlAgent(profile,op,cap)},{error->
            sending=false
            if(error.message=="HTTP 400")status.text="任务或设置已变化，请核对后重试" else report(error)
            render()
            refresh()
        }){
            sending=false
            refresh()
        }
    }

    fun confirm(profile:AgentProfile,op:String) {
        val state=profile.state?:return
        val restart=op=="restart"
        val title=if(restart)"重启" else "停止"
        val detail=buildString{
            if(state.active.isNotEmpty())append("将中断 ${state.active.size} 个运行任务。文件改动会保留，任务不会自动重做。\n\n")
            if(restart)append("将清除外部程序的续接状态，使用会话历史启动后续任务。排队任务继续执行。")
            else append("暂停此 Agent 的全部会话调度。恢复后会继续执行排队任务。")
        }
        AlertDialog.Builder(this).setTitle("$title ${profile.name}？").setMessage(detail)
            .setNegativeButton("取消",null).setPositiveButton("确认$title"){_,_->apply(profile,op)}
            .show().getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(colors.danger)
    }

    fun manage(profile:AgentProfile){
        val state=profile.state?:return
        val items=arrayOf("并发上限","停止 Agent","重启 Agent")
        AlertDialog.Builder(this).setTitle(profile.name).setItems(items){_,idx->
            if(idx==0){
                val choices=listOf("跟随服务器（${state.workers}）")+(1..state.workers).map{"$it 个任务"}
                val selected=(state.concurrency?:0).takeIf{it<=state.workers}?:-1
                AlertDialog.Builder(this).setTitle("同时执行的任务数")
                    .setSingleChoiceItems(choices.toTypedArray(),selected){dialog,choice->
                        dialog.dismiss()
                        if(choice!=selected)apply(profile,"limit",choice.takeIf{it!=0})
                    }.setNegativeButton("取消",null).show()
            }else confirm(profile,if(idx==1)"stop" else "restart")
        }.setNegativeButton("取消",null).show()
    }

    render=fun(){
        val q=query.text.toString().trim()
        val matches=profiles.filter{p->listOf(p.name,p.protocol,p.provider,p.model).any{it.contains(q,true)}}
        cards.removeAllViews()
        for(profile in matches.take(limit)){
            val group=card(cards)
            val head=row(group)
            val state=profile.state
            label(head,profile.name,19f).apply{
                flex()
                maxLines=2
                ellipsize=TextUtils.TruncateAt.END
            }
            if(state!=null)label(head,"●  ${state.status}",13f).apply{
                layoutParams=LinearLayout.LayoutParams(-2,-2)
                setTextColor(if(!state.enabled||state.approvals>0||state.cancelling>0)colors.warning else colors.good)
            }
            val source=if(profile.protocol.isEmpty())""
                else if(profile.discovered)"自动发现" else "配置文件"
            val caption=listOf(profile.protocol.uppercase(),source,profile.provider,profile.model)
                .filter{it.isNotBlank()}.joinToString("  ·  ")
            if(caption.isNotEmpty())label(group,caption,14f).apply{
                setPadding(0,0,0,dp(5))
                maxLines=2
                ellipsize=TextUtils.TruncateAt.END
            }
            if(state!=null){
                val metrics=row(group)
                agentMetric(metrics,"并发","${state.active.size} / ${state.capacity}",true)
                agentMetric(metrics,"排队",state.queued.toString())
                agentMetric(metrics,"会话",state.sessions.toString())
                val meter=row(group).apply{setPadding(0,0,0,dp(12))}
                val parts=minOf(state.capacity,12)
                repeat(parts){i->
                    val used=i*state.capacity<state.active.size*parts
                    val strip=android.view.View(this)
                    strip.background=round(if(used)accent else colors.soft,3)
                    meter.addView(strip,LinearLayout.LayoutParams(0,dp(4),1f).apply{if(i>0)marginStart=dp(4)})
                }
            }
            if(role!="viewer"){
                val actions=row(group)
                small(actions,"新建会话"){
                    createSession(client,listOf(profile.name),projects=projects)
                }.apply{
                    flex();setPadding(0,dp(6),0,dp(6))
                    contentDescription="使用 ${profile.name} 新建会话"
                }
                if(state!=null && (role=="maintainer"||role=="admin")){
                    val toggle=if(state.enabled)"暂停调度" else "恢复调度"
                    small(actions,toggle){apply(profile,if(state.enabled)"drain" else "resume")}.apply{
                        flex(6);setPadding(0,dp(6),0,dp(6))
                        isEnabled=!sending
                        contentDescription="${profile.name} $toggle"
                    }
                    small(actions,"管理"){manage(profile)}.apply{
                        isEnabled=!sending
                        contentDescription="管理 ${profile.name}"
                    }
                }
            }
        }
        if(matches.size>limit)button(cards,"显示更多"){limit+=20;render()}
        if(matches.isEmpty() && !syncing)label(cards,if(q.isEmpty())"暂无可用 Agent" else "没有匹配的 Agent")
    }
    refresh=fun(){
        if(syncing){dirty=true;return}
        syncing=true
        load({
            val info=client.call("status").getJSONObject("data")
            Triple(info.optString("role","viewer"),agentProfiles(info),info.projects())
        },{error->syncing=false;summary.text="未能同步  ·  请刷新";report(error);render()}){(device,rows,availableProjects)->
            syncing=false
            role=device
            profiles=rows
            projects=availableProjects
            val states=rows.mapNotNull{it.state}
            val paused=states.count{!it.enabled}
            summary.text=if(states.size==rows.size)"${rows.size} 个 Agent  ·  $paused 个暂停  ·  ${roleName(role)}"
                else "${rows.size} 个 Agent  ·  ${roleName(role)}"
            counts.removeAllViews()
            if(states.isNotEmpty()){
                metric(counts,states.sumOf{it.active.size}.toString(),"执行中")
                metric(counts,states.sumOf{it.queued}.toString(),"排队")
                val approvals=states.sumOf{it.approvals}
                metric(counts,approvals.toString(),"待审批",approvals>0)
            }
            render()
            if(dirty){dirty=false;refresh()}
        }
    }
    query.observe{limit=20;render()}
    reload.setOnClickListener{status.text="";refresh()}
    poll(client,null){batch,first->
        if(first || (0 until batch.length()).any{
            batch.getJSONObject(it).optString("kind") !in listOf("MessageDelta","TerminalOutput")
        })refresh()
    }
}
