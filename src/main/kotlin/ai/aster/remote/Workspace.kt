package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.Base64
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

private data class Space(val client:RemoteHost,val id:String,val caps:JSONObject) {
    fun enabled(cap:String)=caps.optBoolean(cap)
    fun run(op:String,vararg args:Pair<String,Any>)=client.workspace(id,op,*args)
}

internal fun workspaceAccess(status:JSONObject,session:JSONObject):JSONObject {
    val agentAccess=status.optJSONObject("access")?.optJSONObject(session.optString("agent"))?:JSONObject()
    val project=session.optString("project")
    if(project.isEmpty())return agentAccess
    val configured=status.optJSONArray("configured_projects")
    val managed=status.optBoolean("managed_project_access",false)
    val projectAccess=status.optJSONObject("project_access")
    val modern=status.has("configured_projects") || status.has("managed_project_access") ||
        status.has("project_access")
    val projects=status.optJSONArray("projects")
    if(modern && (projects==null || projects.length()==0))return JSONObject()
    if(projects!=null && projects.length()>0){
        val entry=(0 until projects.length()).mapNotNull{projects.optJSONObject(it)}
            .firstOrNull{it.optString("id")==project}?:return JSONObject()
        val agents=entry.optJSONArray("agents")
        val agent=session.optString("agent")
        if(agents==null || (0 until agents.length()).none{agents.optString(it)==agent})return JSONObject()
    }
    if(!modern)return agentAccess
    val override=when{
        configured!=null->(0 until configured.length()).any{configured.optString(it)==project}
        status.has("managed_project_access")->managed
        else->projectAccess?.has(project)==true
    }
    if(!override)return agentAccess
    return projectAccess?.optJSONObject(project)?:JSONObject()
}

internal fun pendingPush(approvals:JSONArray):Boolean {
    for(i in 0 until approvals.length()){
        val item=approvals.getJSONObject(i)
        if(item.optString("state") !in listOf("pending","approved") || item.optString("kind")!="git")continue
        val change=runCatching{JSONObject(item.optString("details")).optJSONObject("change")}.getOrNull()
        if(change?.optString("operation")=="push")return true
    }
    return false
}

internal fun MainActivity.workspace(client:RemoteHost,id:String){
    change("工作区"){thread(client,id)}
    load({
        val status=client.call("status").getJSONObject("data")
        val sessions=client.call("sessions").getJSONArray("data")
        val current=(0 until sessions.length()).map{sessions.getJSONObject(it)}.first{it.getString("id")==id}
        val access=workspaceAccess(status,current)
        Space(client,id,access)
    }){s->
        val menu=card()
        label(menu,"项目工具",19f)
        if(s.enabled("files"))button(menu,"文件浏览与搜索",true){files(s,".")}
        if(s.enabled("git"))button(menu,"Git 与工作树"){git(s)}
        if(s.enabled("terminal"))button(menu,"终端"){terminals(client,id)}
        if(menu.childCount==1)label(menu,"此 Agent 没有已开启的工作区工具。",14f)
        button(menu,"审批记录"){approvals(s)}
    }
}

private fun MainActivity.approvals(s:Space) {
    change("审批记录"){workspace(s.client,s.id)}
    small(toolbar,"刷新"){approvals(s)}
    load({s.client.call("approvals","session" to s.id).getJSONArray("data")}){items->
        if(items.length()==0)label(page,"暂无审批记录")
        for(i in 0 until items.length()){
            val item=items.getJSONObject(i)
            val state=item.getString("state")
            val details=item.optString("details")
            if(state=="pending" && details.isNotEmpty() && role in listOf("admin","reviewer","maintainer"))
                review(s.client,page,item.getString("id"),details){approvals(s)}
            else{
                val box=card()
                val kind=when(item.getString("kind")){"file_write"->"文件变更";"git"->"Git";else->item.getString("kind")}
                label(box,"$kind   ·   ${stateName(state)}",17f)
                if(details.isNotEmpty())button(box,"查看详情"){
                    val body=stack().apply{setPadding(dp(16),0,dp(16),0)}
                    label(body,runCatching{JSONObject(details).toString(2)}.getOrDefault(details),14f)
                        .typeface=Typeface.MONOSPACE
                    AlertDialog.Builder(this).setTitle(kind).setView(ScrollView(this).apply{addView(body)})
                        .setPositiveButton("完成",null).show()
                }
            }
        }
    }
}

private fun MainActivity.requestChange(s:Space,op:String,vararg args:Pair<String,Any>){
    load({s.run(op,*args).getJSONObject("data")}){result->
        Toast.makeText(this,"变更已提交  ·  ${stateName(result.getString("state"))}",Toast.LENGTH_SHORT).show()
        thread(s.client,s.id)
    }
}

private fun MainActivity.files(s:Space,path:String){
    fun child(name:String)=if(path==".")name else "$path/$name"
    change("文件"){if(path==".")workspace(s.client,s.id) else files(s,path.substringBeforeLast('/',"."))}
    label(page,if(path==".")"项目根目录" else path,15f)
    val search=row(page)
    val query=field(search,"搜索文件名或内容").apply {setSingleLine();flex()}
    small(search,"搜索"){
        val q=query.text.toString().trim()
        if(q.isEmpty()){files(s,path);return@small}
        load({s.run("find","path" to path,"query" to q).getJSONObject("data")}){result->
            change("搜索结果"){files(s,path)}
            val matches=result.getJSONArray("items")
            label(page,"$q   ·   ${matches.length()} 项",16f)
            if(result.getBoolean("truncated"))label(page,"部分内容未显示，请缩小搜索范围。",13f)
            for(i in 0 until matches.length()){
                val match=matches.getJSONObject(i)
                val full=match.getString("path")
                val where=if(match.isNull("line"))full else full+"  ·  第 "+match.getLong("line")+" 行"
                val item=card()
                button(item,where){ file(s,full,path) }
                label(item,match.getString("preview"),14f).typeface=Typeface.MONOSPACE
            }
        }
    }
    if(s.enabled("write_files")){
        val actions=row(page).apply{setPadding(0,dp(10),0,0)}
        small(actions,"新建文件"){ promptDialog("新建文件","输入文件名"){name->
            edit(s,child(name),path,null)
        }}.flex()
        small(actions,"上传文件"){
            document{uri->
                load({
                    val (name,bytes)=StagedFile.read(contentResolver,uri,1048576)
                    Triple(name,Base64.encodeToString(bytes,Base64.NO_WRAP),digest(bytes))
                }){(name,data,hash)->
                    promptDialog("上传到当前目录","文件名",name.substringAfterLast('/')){value->
                        if('/' in value || '\\' in value) status.text="请输入文件名"
                        else requestChange(s,"upload","path" to child(value),"base64" to data,"sha256" to hash)
                    }
                }
            }
        }.flex(8)
    }
    load({s.run("list","path" to path).getJSONArray("data")}){items->
        val list=card()
        if(items.length()==0)label(list,"目录为空",14f)
        var next=0
        fun more(){
            val end=minOf(items.length(),next+60)
            while(next<end){
                val entry=items.getJSONObject(next++)
                val name=entry.getString("name")
                val full=child(name)
                val dir=entry.getBoolean("directory")
                button(list,if(dir)"▸   $name /" else name){
                    if(dir)files(s,full) else file(s,full,path)
                }.apply{
                    gravity=android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
                    if(!dir){background=round(colors.field);setTextColor(navy)}
                }
            }
            if(next<items.length()){
                lateinit var marker:Button
                marker=button(list,"加载更多"){list.removeView(marker);more()}
            }
        }
        more()
    }
}

private fun MainActivity.file(s:Space,full:String,path:String){
    change("文件预览"){files(s,path)}
    val name=full.substringAfterLast('/')
    val box=card()
    label(box,full,17f)
    val tools=row(box)
    small(tools,"下载"){
        document(name){uri->
            load({
                val data=s.run("download","path" to full).getJSONObject("data")
                val bytes=Base64.decode(data.getString("base64"),Base64.DEFAULT)
                if(digest(bytes)!=data.getString("sha256")) throw UserMessage("文件校验失败")
                requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{it.write(bytes)}
            }){ Toast.makeText(this,"下载完成",Toast.LENGTH_SHORT).show() }
        }
    }.flex()
    if(role!="viewer")small(tools,"引用到对话"){
        load({StagedFile.download(name,s.run("download","path" to full).getJSONObject("data"))}){file->
            runCatching{s.client.drafts.getOrPut(s.id){TurnDraft()}.attach(file)}
                .onFailure(::report).onSuccess{thread(s.client,s.id)}
        }
    }.flex(6)
    if(s.enabled("git_write")){
        val actions=row(box).apply{setPadding(0,dp(8),0,0)}
        for((op,text) in listOf("stage" to "暂存","unstage" to "取消暂存")){
            small(actions,text){gitChange(s,op,"path",full.removePrefix("./"))}.flex(if(op=="stage")0 else 6)
        }
    }
    val preview=label(page,"读取中…",14f)
    load({s.run("read","path" to full).getString("data")},{
        preview.text="文件未能以文本预览，可尝试下载。"
    }){text->
        if(s.enabled("write_files")){
            button(box,"编辑文件",true){edit(s,full,path,text)}
            button(box,"申请删除"){
                AlertDialog.Builder(this).setTitle("提交删除审批？").setMessage(full)
                    .setNegativeButton("取消",null).setPositiveButton("提交"){_,_->
                        requestChange(s,"remove_file","path" to full,"expected" to text)
                    }.show()
            }
        }
        preview.typeface=Typeface.MONOSPACE
        preview.text=text.take(65536).ifEmpty{"空文件"}+if(text.length>65536)"\n… 预览已截断" else ""
    }
}

private fun MainActivity.edit(s:Space,full:String,path:String,original:String?){
    change(if(original==null)"新建文件" else "编辑文件"){files(s,path)}
    label(page,full)
    val editor=field(page,"正文").apply{minLines=12;typeface=Typeface.MONOSPACE;setText(original.orEmpty())}
    button(dock,"提交修改审批",true){
        val content=editor.text.toString()
        if(original==null)requestChange(s,"create_file","path" to full,"content" to content)
        else if(original==content)status.text="内容尚未修改"
        else requestChange(s,"write","path" to full,"expected" to original,"content" to content)
    }
}

private fun MainActivity.gitChange(s:Space,op:String,key:String,value:String) {
    requestChange(s,"git_write","change" to JSONObject().put("operation",op).put(key,value))
}

private fun MainActivity.git(s:Space){
    change("Git 与工作树"){workspace(s.client,s.id)}
    val actions=card()
    val display=label(page,"",14f).apply{typeface=Typeface.MONOSPACE}
    var serial=0
    fun refresh(op:String){
        val request=++serial
        display.text="正在读取…"
        load({
            val reply=if(op=="git_diff"||op=="staged")s.run("git_diff","staged" to (op=="staged")) else s.run(op)
            val data=reply.getString("data")
            val text=SpannableStringBuilder()
            for(line in data.take(98304).lineSequence()){
                val start=text.length
                text.append(line).append('\n')
                val color=when{
                    line.startsWith("+")->colors.good
                    line.startsWith("-")->colors.danger
                    line.startsWith("@@")->colors.tint
                    else->continue
                }
                text.setSpan(ForegroundColorSpan(color),start,text.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if(data.isBlank())text.append("无变更")
            if(data.length>98304)text.append("预览已截断。")
            text
        }){if(serial==request)display.text=it}
    }
    val options=listOf("git_status" to "状态","git_branches" to "分支","git_log" to "历史","worktrees" to "工作树",
        "git_diff" to "未暂存差异","staged" to "已暂存差异")
    for(line in options.chunked(2)){
        val group=row(actions).apply{setPadding(0,dp(6),0,0)}
        line.forEachIndexed{index,(op,title)->small(group,title){refresh(op)}.flex(index*6)}
    }
    if(s.enabled("git_write")){
        button(actions,"申请变更",true){
            val changes=mutableListOf("stage" to "暂存文件","unstage" to "取消暂存文件","commit" to "提交暂存区",
                "create_branch" to "创建分支","switch_branch" to "切换分支")
            if(s.enabled("worktrees"))changes.addAll(listOf("add_worktree" to "创建工作树","remove_worktree" to "移除工作树"))
            AlertDialog.Builder(this).setTitle("选择 Git 操作").setItems(changes.map{it.second}.toTypedArray()){_,pos->
                val (op,title)=changes[pos]
                val (key,hint)=when(op){
                    "commit"->"message" to "提交说明"
                    "stage","unstage"->"path" to "文件的相对路径"
                    else->"branch" to "分支名"
                }
                promptDialog(title,hint){value->gitChange(s,op,key,value)}
            }.show()
        }
        lateinit var push:Button
        var requesting=false
        var pending=false
        fun renderPush(){
            push.text=if(pending)"推送待审批" else "推送当前分支"
            push.isEnabled=!requesting && !pending
        }
        push=button(actions,"推送当前分支"){
            if(requesting || pending)return@button
            requesting=true
            renderPush()
            load({
                val approvals=s.client.call("approvals","session" to s.id).getJSONArray("data")
                if(pendingPush(approvals))false else {
                    s.run("git_write","change" to JSONObject().put("operation","push"))
                    true
                }
            },{error->
                requesting=false
                renderPush()
                report(error)
            }){submitted->
                requesting=false
                pending=true
                renderPush()
                if(submitted){
                    Toast.makeText(this,"推送审批已提交  ·  ${stateName("pending")}",Toast.LENGTH_SHORT).show()
                    thread(s.client,s.id)
                }
            }
        }
        renderPush()
        load({pendingPush(s.client.call("approvals","session" to s.id).getJSONArray("data"))},{_ -> }){
            if(it){pending=true;renderPush()}
        }
        label(actions,"仅推送当前分支已配置的 upstream。",13f)
    }
    refresh("git_status")
}
