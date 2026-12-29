package ai.aster.remote

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.security.KeyChain
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.text.method.ScrollingMovementMethod
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private lateinit var scroll: ScrollView
    private lateinit var chooseCa: Button
    private val devices by lazy { Devices(applicationContext) }
    private var alias:String?=null
    private var ca:Uri?=null
    private var generation=0
    private var resumePoll:(()->Unit)?=null
    private var foreground=false
    private var navigateBack:(()->Unit)?=null
    private var role="viewer"
    private val accent=Color.rgb(46,90,226)
    private val navy=Color.rgb(24,42,70)
    private val muted=Color.rgb(87,109,138)
    private fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    private fun round(color:Int)=GradientDrawable().apply { setColor(color); cornerRadius=dp(14).toFloat() }
    private fun stack()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun change(name:String,back:(()->Unit)?=null){
        generation++
        resumePoll=null
        navigateBack=back
        page.removeAllViews()
        status.textSize=19f
        status.setTextColor(navy)
        status.setPadding(0,dp(6),0,dp(6))
        status.visibility=View.VISIBLE
        status.text="Aster    /    $name"
        scroll.scrollTo(0,0)
        if(back!=null) button(page,"‹  返回",false,back)
    }
    private fun card(parent:LinearLayout=page):LinearLayout=stack().apply{
        background=round(Color.WHITE)
        setPadding(dp(14),dp(10),dp(14),dp(12))
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12) })
    }
    private fun label(parent:LinearLayout,value:String,size:Float=15f)=TextView(this).apply{
        text=value
        textSize=size
        setTextColor(if(size<15) muted else navy)
        if(size>=18) setTypeface(typeface,Typeface.BOLD)
        setTextIsSelectable(true)
        setPadding(0,dp(6),0,dp(6))
        parent.addView(this)
    }
    private fun button(parent:LinearLayout,title:String,primary:Boolean=false,action:()->Unit)=Button(this).apply{
        text=title
        textSize=15f
        isAllCaps=false
        elevation=0f
        stateListAnimator=null
        background=android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(36,18,46,96)),
            round(if(primary)accent else Color.rgb(232,239,254)),null)
        setTextColor(if(primary)Color.WHITE else accent)
        setPadding(dp(14),dp(9),dp(14),dp(9))
        setOnClickListener{action()}
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(7)})
    }
    private fun field(parent:LinearLayout,hintText:String,secret:Boolean=false)=EditText(this).apply{
        hint=hintText
        textSize=16f
        setTextColor(navy)
        setHintTextColor(muted)
        isSaveEnabled=false
        background=round(Color.rgb(244,247,252)).apply { setStroke(dp(1), Color.rgb(219,229,241)) }
        setPadding(dp(13),dp(12),dp(13),dp(12))
        minHeight=dp(48)
        if(secret) inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
    }
    private fun <T> load(job:()->T,success:(T)->Unit){
        val version=generation
        worker.execute{
            val result=runCatching(job)
            runOnUiThread{
                if(version==generation && !isDestroyed){
                    result.onSuccess(success).onFailure{status.text="请求失败  ·  "+(it.message?.takeIf{v->v.startsWith("HTTP ")}?:"请检查地址、权限与网络")}
                }
            }
        }
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        // Apply content padding inside the surface that consumes system bar insets.
        val surface=FrameLayout(this).apply {
            fitsSystemWindows=true
            setBackgroundColor(Color.rgb(245,248,253))
        }
        val root=stack().apply {
            setPadding(dp(16),dp(6),dp(16),dp(12))
        }
        surface.addView(root)
        status=label(root,"Aster",19f)
        page=stack()
        scroll=ScrollView(this).apply{addView(page)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        setContentView(surface)
        connection()
    }

    private fun connection(){
        change("服务器")
        alias=null
        ca=null
        role="viewer"
        val brand=LinearLayout(this).apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(6),dp(16),dp(6),dp(10))
        }
        page.addView(brand)
        brand.addView(ImageView(this).apply {
            setImageDrawable(applicationInfo.loadIcon(packageManager))
        },LinearLayout.LayoutParams(dp(54),dp(54)))
        val heading=stack().apply { setPadding(dp(14),0,0,0) }
        brand.addView(heading)
        label(heading,"Aster",26f).setPadding(0,0,0,0)
        label(heading,"连接远程工作区",14f).setPadding(0,dp(3),0,0)
        status.text=""
        status.setTextColor(Color.rgb(182,48,54))
        status.textSize=15f
        status.setPadding(0,0,0,0)
        val tabs=LinearLayout(this).apply {
            background=round(Color.rgb(228,235,247))
            setPadding(dp(4),dp(4),dp(4),dp(4))
        }
        page.addView(tabs)
        fun tab(title:String)=Button(this).apply {
            text=title
            textSize=15f
            isAllCaps=false
            elevation=0f
            stateListAnimator=null
            tabs.addView(this,LinearLayout.LayoutParams(0,dp(44),1f))
        }
        val direct=tab("令牌登录")
        val inviteTab=tab("邀请配对")
        val connect=card()
        label(connect,"工作区地址",18f)
        val hint=label(connect,"填写服务器或中继的 HTTPS 地址",14f)
        val address=field(connect,"https://").apply {
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        val token=field(connect,"访问令牌",true)
        val login=button(connect,"连接工作区",true){
            if(address.text.isBlank() || token.text.isBlank()){
                status.text="请输入服务器地址和访问令牌"
                return@button
            }
            val origin=address.text.toString().trim()
            val bearer=token.text.toString().trim()
            val identity=alias
            val root=ca
            load({
                val client=RemoteHost(applicationContext,origin,bearer,identity,root)
                client.call("status")
                client
            }){sessions(it)}
        }
        val paired=stack()
        page.addView(paired)
        for(origin in devices.origins()){
            val saved=card(paired)
            label(saved,origin,17f)
            button(saved,"连接已配对设备"){
                load({RemoteHost(applicationContext,origin,devices.read(origin),null,null)}){sessions(it)}
            }
            button(saved,"移除本地凭据"){devices.forget(origin);connection()}
        }
        val pairing=stack()
        connect.addView(pairing)
        label(pairing,"设备配对",19f)
        label(pairing,"粘贴桌面邀请，确认主机地址后再提交。",14f)
        val link=field(pairing,"aster://pair?…",true)
        val name=field(pairing,"设备名称")
        button(pairing,"申请配对",true){
            val invite=runCatching{Invitation(link.text.toString())}.getOrNull()
            val device=name.text.toString().trim()
            if(invite==null||device.isEmpty()){status.text="请检查邀请和设备名称";return@button}
            val origin=invite.origin?:address.text.toString().trim()
            AlertDialog.Builder(this).setTitle("确认配对主机").setMessage(origin).setNegativeButton("取消",null)
                .setPositiveButton("提交"){_,_->
                    load({
                        val client=RemoteHost(applicationContext,origin,"",null,null)
                        val key=client.enroll(invite,device)
                        devices.save(origin,key.getString("token"))
                        key.getString("fingerprint")
                    }){fingerprint->
                        connection()
                        AlertDialog.Builder(this).setTitle("请在桌面核对指纹并授权")
                            .setMessage(fingerprint).setPositiveButton("知道了",null).show()
                    }
                }.show()
        }
        val relay=card()
        val certificates=stack()
        lateinit var toggle:Button
        toggle=button(relay,"证书中继   ＋"){
            val opening=certificates.visibility!=View.VISIBLE
            certificates.visibility=if(opening) View.VISIBLE else View.GONE
            toggle.text=if(opening) "证书中继   −" else "证书中继   ＋"
        }
        relay.addView(certificates)
        certificates.visibility=View.GONE
        fun select(inviting:Boolean){
            status.text=""
            token.text.clear()
            link.text.clear()
            hint.text=if(inviting) "仅当邀请未包含主机时需要填写地址" else "填写服务器或中继的 HTTPS 地址"
            pairing.visibility=if(inviting) View.VISIBLE else View.GONE
            for(view in listOf(token,login,paired,relay)){
                view.visibility=if(inviting) View.GONE else View.VISIBLE
            }
            for(tab in listOf(direct,inviteTab)){
                tab.isSelected=(tab==inviteTab)==inviting
                tab.background=round(if(tab.isSelected) Color.WHITE else Color.TRANSPARENT)
                tab.setTextColor(if(tab.isSelected) accent else muted)
            }
        }
        direct.setOnClickListener{if(!direct.isSelected) select(false)}
        inviteTab.setOnClickListener{if(!inviteTab.isSelected) select(true)}
        select(false)
        chooseCa=button(certificates,"选择服务器 CA"){
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
            },1)
        }
        val certificate=label(certificates,"未选择客户端证书",14f)
        fun clearCertificate(){
            ca=null
            alias=null
            certificate.text="未选择客户端证书"
            chooseCa.text="选择服务器 CA"
        }
        address.addTextChangedListener(object:TextWatcher {
            override fun beforeTextChanged(text:CharSequence?,start:Int,count:Int,after:Int) = Unit
            override fun onTextChanged(text:CharSequence?,start:Int,before:Int,count:Int) = Unit
            override fun afterTextChanged(text:Editable?){
                token.text.clear()
                clearCertificate()
                status.text=""
            }
        })
        button(certificates,"选择设备证书"){
            KeyChain.choosePrivateKeyAlias(this,{v->runOnUiThread{alias=v;certificate.text=v?:"未选择"}},null,null,null as String?,-1,alias)
        }
        button(certificates,"清除当前证书"){ clearCertificate() }
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1&&resultCode==RESULT_OK){ca=data?.data;chooseCa.text="更换服务器 CA"}
    }
    private fun sessions(client:RemoteHost){
        change("会话"){connection()}
        button(page,"刷新会话"){sessions(client)}
        load({
            client.call("status").getJSONObject("data") to client.call("sessions").getJSONArray("data")
        }){(info,list)->
            role=info.optString("role","viewer")
            val agents=info.getJSONArray("agents")
            val create=card()
            label(create,"${agents.length()} 个 Agent   ·   $role",14f)
            if(role!="viewer"){
                val selector=Spinner(this)
                selector.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,List(agents.length()){agents.getString(it)})
                create.addView(selector)
                val title=field(create,"会话标题")
                button(create,"新建会话",true){
                    val agent=selector.selectedItem?.toString()?:return@button
                    val name=title.text.toString().trim()
                    if(name.isNotEmpty())load({client.call("create","agent" to agent,"title" to name).getJSONObject("data")}){thread(client,it.getString("id"))}
                }
            }
            val filter=field(page,"筛选标题或 Agent")
            val results=stack()
            button(page,"筛选"){renderSessions(client,results,list,filter.text.toString())}
            page.addView(results)
            renderSessions(client,results,list,"")
        }
    }
    private fun renderSessions(client:RemoteHost,results:LinearLayout,items:JSONArray,query:String){
        results.removeAllViews()
        for(i in 0 until items.length()){
            val s=items.getJSONObject(i)
            val id=s.getString("id")
            val agent=s.getString("agent")
            val title=s.getString("title")
            if(!(title+agent).contains(query,true))continue
            val row=card(results)
            label(row,agent,14f)
            if(s.getBoolean("archived")){
                label(row,"已归档  ·  $title")
                if(role!="viewer")button(row,"恢复会话"){load({client.call("archive","session" to id,"archived" to false)}){sessions(client)}}
            }else button(row,title){thread(client,id)}
        }
    }
    private fun poll(client:RemoteHost,sid:String,events:(JSONArray,Boolean)->Unit){
        var cursor=0L
        var first=true
        fun cycle(){
            val version=generation
            if(!foreground)return
            val after=cursor
            load({runCatching{client.call("events","session" to sid,"after" to after,"wait_ms" to 700).getJSONArray("data")}}){result->
                result.onSuccess{batch->
                    if(first||batch.length()>0)events(batch,first)
                    if(batch.length()>0)cursor=batch.getJSONObject(batch.length()-1).getLong("seq")
                    first=false
                }.onFailure{status.text="连接中断  ·  正在重试"}
                page.postDelayed({if(generation==version)cycle()},if(result.isSuccess)100L else 2500L)
            }
        }
        resumePoll=::cycle
        cycle()
    }
    private fun thread(client:RemoteHost,id:String){
        change("对话"){sessions(client)}
        button(page,"工作区  ·  文件、Git 与终端"){workspace(client,id)}
        val turns=stack()
        page.addView(turns)
        val composer=card()
        if(role!="viewer"){
            val draft=field(composer,"输入任务…")
            var pending:Pair<String,String>?=null
            button(composer,"发送",true){
                val prompt=draft.text.toString()
                if(prompt.isBlank())return@button
                val req=pending?.takeIf{it.first==prompt}?:(prompt to UUID.randomUUID().toString())
                pending=req
                load({client.call("submit","session" to id,"prompt" to prompt,"id" to req.second)}){
                    if(pending==req&&draft.text.toString()==prompt)draft.text.clear()
                    pending=null
                }
            }
            button(composer,"创建会话分支"){load({client.call("fork","session" to id,"title" to "会话分支").getJSONObject("data")}){thread(client,it.getString("id"))}}
            button(composer,"归档会话"){load({client.call("archive","session" to id,"archived" to true)}){sessions(client)}}
        }
        poll(client,id){_,_->
            load({client.call("history","session" to id).getJSONArray("data") to client.call("approvals","session" to id).getJSONArray("data")}){(history,approvals)->
                turns.removeAllViews()
                for(i in 0 until approvals.length()){
                    val a=approvals.getJSONObject(i)
                    if(a.getString("state")=="pending")review(client,turns,a.getString("id"),a.getString("details"))
                }
                for(i in 0 until history.length()){
                    val t=history.getJSONObject(i)
                    val row=card(turns)
                    label(row,t.getString("prompt"),18f)
                    label(row,t.getString("state"),13f)
                    label(row,t.getString("output"))
                    if(!t.isNull("error"))label(row,t.getString("error"))
                    if(role!="viewer"&&t.getString("state") in listOf("queued","running")){
                        button(row,"停止"){load({client.call("cancel","id" to t.getString("id"))}){}}
                    }
                    if(!t.isNull("approval")&&!t.isNull("approval_details"))review(client,row,t.getString("approval"),t.getString("approval_details"))
                }
            }
        }
    }
    private fun review(client:RemoteHost,parent:LinearLayout,id:String,details:String){
        if(details.isEmpty())return
        val item=card(parent)
        label(item,"待审批",18f)
        val json=runCatching{JSONObject(details)}.getOrNull()
        if(json?.has("before")==true&&json.has("after")){
            label(item,json.optString("path"))
            label(item,"原始内容",14f)
            label(item,json.optString("before")).setTextColor(Color.rgb(156,33,54))
            label(item,"修改内容",14f)
            label(item,json.optString("after")).setTextColor(Color.rgb(0,113,84))
        }else label(item,details)
        for(allow in listOf(false,true)){
            button(item,if(allow)"批准一次" else "拒绝",allow){load({client.call("decide","id" to id,"allow" to allow)}){}}
        }
    }
    private fun workspace(client:RemoteHost,id:String,path:String="."){
        change("工作区"){thread(client,id)}
        val tools=card()
        label(tools,"Git 与工作树",18f)
        val display=label(tools,"").apply{typeface=Typeface.MONOSPACE}
        for((op,title) in listOf("git_status" to "状态","git_branches" to "分支","git_log" to "历史","worktrees" to "工作树","git_diff" to "未暂存差异","staged" to "已暂存差异")){
            button(tools,title){
                load({if(op=="git_diff"||op=="staged")client.workspace(id,"git_diff","staged" to (op=="staged"))else client.workspace(id,op)}){display.text=it.getString("data").ifBlank{"无变更"}}
            }
        }
        if(role in listOf("admin","maintainer")){
            button(page,"管理终端"){terminals(client,id)}
        }
        val files=card()
        label(files,path,18f)
        if(path!=".")button(files,"上一级"){workspace(client,id,path.substringBeforeLast('/',"."))}
        load({client.workspace(id,"list","path" to path).getJSONArray("data")}){list->
            for(i in 0 until list.length()){
                val f=list.getJSONObject(i)
                val name=f.getString("name")
                val full=if(path==".")name else "$path/$name"
                if(f.getBoolean("directory"))button(files,"$name /"){workspace(client,id,full)}
                else button(files,name){load({client.workspace(id,"read","path" to full).getString("data")}){text->
                    change("文件"){workspace(client,id,path)}
                    label(page,full,18f)
                    val edit=field(page,"正文").apply{setText(text);typeface=Typeface.MONOSPACE}
                    if(role!="viewer")button(page,"提交修改审批",true){
                        val value=edit.text.toString()
                        load({client.workspace(id,"write","path" to full,"expected" to text,"content" to value)}){thread(client,id)}
                    }
                }}
            }
        }
    }
    private fun terminals(client:RemoteHost,id:String){
        change("终端"){workspace(client,id)}
        button(page,"新建终端",true){load({client.workspace(id,"open_terminal","rows" to 24,"cols" to 80)}){terminal(client,id,it.getString("data"))}}
        load({client.workspace(id,"terminals").getJSONArray("data")}){items->
            for(i in 0 until items.length()){
                val term=items.getString(i)
                button(page,"连接  ·  "+term.take(8)){terminal(client,id,term)}
            }
        }
    }
    private fun terminal(client:RemoteHost,id:String,term:String){
        change("终端  ·  "+term.take(8)){terminals(client,id)}
        val screen=label(page,"",13f).apply{
            typeface=Typeface.MONOSPACE
            setTextColor(Color.WHITE)
            background=round(navy)
            setPadding(dp(10),dp(10),dp(10),dp(10))
            height=dp(300)
            gravity=Gravity.TOP
            movementMethod=ScrollingMovementMethod()
        }
        val input=field(page,"终端输入")
        button(page,"发送",true){
            val data=input.text.toString()
            load({client.workspace(id,"input","id" to term,"data" to data+"\r")}){if(input.text.toString()==data)input.text.clear()}
        }
        button(page,"Ctrl + C"){load({client.workspace(id,"input","id" to term,"data" to "\u0003")}){}}
        button(page,"关闭终端"){load({client.workspace(id,"close_terminal","id" to term)}){terminals(client,id)}}
        poll(client,id){batch,_->
            val text=StringBuilder(screen.text)
            for(i in 0 until batch.length()){
                val event=batch.getJSONObject(i)
                if(event.optString("kind")!="TerminalOutput")continue
                val payload=JSONObject(event.getString("text"))
                if(payload.optString("id")==term)text.append(String(Base64.decode(payload.getString("base64"),Base64.DEFAULT),Charsets.UTF_8))
            }
            screen.text=text.toString().takeLast(32000)
        }
    }
    override fun onStart(){super.onStart();foreground=true;resumePoll?.invoke()}
    override fun onStop(){foreground=false;if(resumePoll!=null)generation++;super.onStop()}
    override fun onDestroy(){generation++;worker.shutdownNow();super.onDestroy()}
    override fun onBackPressed(){navigateBack?.invoke()?:super.onBackPressed()}
}
