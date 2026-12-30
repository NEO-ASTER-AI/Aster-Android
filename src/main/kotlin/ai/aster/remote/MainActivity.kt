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
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newFixedThreadPool(3)
    internal lateinit var page: LinearLayout
    internal lateinit var status: TextView
    internal lateinit var scroll: ScrollView
    internal lateinit var toolbar: LinearLayout
    internal lateinit var dock: LinearLayout
    private lateinit var chooseCa: Button
    private val devices by lazy { Devices(applicationContext) }
    private var alias:String?=null
    private var ca:Uri?=null
    internal var generation=0
    private var pollEpoch=0
    private var resumePoll:(()->Unit)?=null
    private var foreground=false
    private var navigateBack:(()->Unit)?=null
    internal var role="viewer"
    internal val colors by lazy { Palette(this) }
    internal val accent get()=colors.accent
    internal val navy get()=colors.primary
    internal val muted get()=colors.muted
    internal fun dp(n:Int)=(n*resources.displayMetrics.density).toInt()
    internal fun round(color:Int,radius:Int=14)=GradientDrawable().apply {
        setColor(color)
        cornerRadius=dp(radius).toFloat()
    }
    internal fun stack()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    internal fun row(parent:LinearLayout)=LinearLayout(this).apply {
        gravity=Gravity.CENTER_VERTICAL
        parent.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    internal fun View.flex(gap:Int=0) {
        layoutParams=LinearLayout.LayoutParams(0,-2,1f).apply { marginStart=dp(gap) }
    }
    internal fun change(name:String,back:(()->Unit)?=null){
        generation++
        pollEpoch++
        resumePoll=null
        navigateBack=back
        documentResult=null
        toolbar.removeAllViews()
        toolbar.visibility=View.VISIBLE
        page.removeAllViews()
        dock.removeAllViews()
        status.text=""
        scroll.scrollTo(0,0)
        if(back!=null) button(toolbar,"‹",false,back).apply {
            contentDescription="返回"
            textSize=28f
            setPadding(0,0,0,0)
            layoutParams=LinearLayout.LayoutParams(dp(44),dp(44))
        }
        label(toolbar,name,19f).apply {
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            setTextIsSelectable(false)
            flex(12)
        }
    }
    internal fun card(parent:LinearLayout=page):LinearLayout=stack().apply{
        background=round(colors.surface,19).apply { setStroke(dp(1),this@MainActivity.colors.edge) }
        setPadding(dp(16),dp(12),dp(16),dp(15))
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(12) })
    }
    internal fun label(parent:LinearLayout,value:String,size:Float=15f)=TextView(this).apply{
        text=value
        textSize=size
        setTextColor(if(size<15) muted else navy)
        if(size>=18) setTypeface(typeface,Typeface.BOLD)
        setTextIsSelectable(true)
        setLineSpacing(dp(2).toFloat(),1.05f)
        setPadding(0,dp(6),0,dp(6))
        parent.addView(this,LinearLayout.LayoutParams(-1,-2))
    }
    internal fun button(parent:LinearLayout,title:String,primary:Boolean=false,action:()->Unit)=Button(this).apply{
        text=title
        textSize=15f
        isAllCaps=false
        minWidth=0
        minimumWidth=0
        minHeight=dp(46)
        elevation=0f
        stateListAnimator=null
        typeface=Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background=android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(Color.argb(38,95,128,222)),
            round(if(primary)accent else colors.soft,13),null)
        setTextColor(if(primary)colors.onAccent else colors.tint)
        setPadding(dp(12),dp(8),dp(12),dp(8))
        setOnClickListener{action()}
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
    }
    internal fun small(parent:LinearLayout,title:String,action:()->Unit)=button(parent,title,false,action).apply {
        textSize=14f
        setPadding(dp(11),dp(6),dp(11),dp(6))
        minHeight=dp(42)
        layoutParams=LinearLayout.LayoutParams(-2,-2).apply { marginStart=dp(5) }
    }
    internal fun field(parent:LinearLayout,hintText:String,secret:Boolean=false)=EditText(this).apply{
        hint=hintText
        textSize=16f
        setTextColor(navy)
        setHintTextColor(muted)
        isSaveEnabled=false
        background=round(colors.field,13).apply { setStroke(dp(1), this@MainActivity.colors.edge) }
        setPadding(dp(14),dp(12),dp(14),dp(12))
        minHeight=dp(50)
        if(secret){
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            setSingleLine()
        }
        parent.addView(this,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(8)})
    }
    internal fun EditText.observe(block:(String)->Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=Unit
            override fun afterTextChanged(s:Editable?){ block(s?.toString().orEmpty()) }
        })
    }
    internal fun report(error:Throwable) {
        status.text=when {
            error is UserMessage -> error.message
            error.message=="HTTP 401" -> "设备尚未获准或凭据已失效"
            error.message=="HTTP 403" -> "此设备没有操作权限"
            error.message=="HTTP 400" -> "操作未被接受，请检查内容及当前版本"
            else -> "未能完成请求，请检查地址与网络"
        }
    }
    internal fun <T> load(job:()->T,failed:(Throwable)->Unit={report(it)},success:(T)->Unit){
        val version=generation
        worker.execute{
            val result=runCatching(job)
            runOnUiThread{
                if(version==generation && !isDestroyed && !isFinishing){
                    result.mapCatching(success).onFailure(failed)
                }
            }
        }
    }
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val surface=FrameLayout(this).apply {
            fitsSystemWindows=true
            setBackgroundColor(colors.background)
        }
        val root=stack().apply { setPadding(dp(16),dp(6),dp(16),dp(10)) }
        surface.addView(root,FrameLayout.LayoutParams(
            if(resources.configuration.screenWidthDp>740) dp(720) else -1, -1,Gravity.CENTER_HORIZONTAL))
        toolbar=row(root)
        status=label(root,"",14f).apply{
            setTextColor(colors.danger)
            setPadding(0,0,0,0)
            visibility=View.GONE
            addTextChangedListener(object:TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=Unit
                override fun afterTextChanged(s:Editable?){ visibility=if(s.isNullOrBlank())View.GONE else View.VISIBLE }
            })
        }
        page=stack().apply { setPadding(0,0,0,dp(14)) }
        scroll=ScrollView(this).apply{addView(page)}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        dock=stack()
        root.addView(dock,LinearLayout.LayoutParams(-1,-2))
        setContentView(surface)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val bars=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if(colors.night) 0 else bars,bars)
        }
        if(android.os.Build.VERSION.SDK_INT>=33){
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT
            ){navigateBack?.invoke()?:finish()}
        }
        val invitation = scannedInvitation(intent)
        connection(invitation)
        if(invitation == null && intent?.action == Intent.ACTION_VIEW && intent.data != null){
            status.text = "扫码邀请无效，请检查链接"
        }
        setIntent(Intent(Intent.ACTION_MAIN))
    }

    private fun scannedInvitation(intent:Intent?):String? {
        val link = intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString ?: return null
        return link.takeIf { runCatching { Invitation(it) }.isSuccess }
    }

    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent)
        setIntent(intent)
        val invitation = scannedInvitation(intent)
        if(invitation != null) connection(invitation)
        else if(intent.action == Intent.ACTION_VIEW && intent.data != null){
            status.text = "扫码邀请无效，请检查链接"
        }
        setIntent(Intent(Intent.ACTION_MAIN))
    }

    internal fun connection(invitation:String?=null){
        change("服务器")
        alias=null
        ca=null
        role="viewer"
        toolbar.visibility=View.GONE
        page.addView(AsterBanner(this),LinearLayout.LayoutParams(-1,dp(126)).apply {
            topMargin=dp(8)
            bottomMargin=dp(17)
        })
        val tabs=LinearLayout(this).apply {
            background=round(colors.edge,15)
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
                tab.background=round(if(tab.isSelected) colors.surface else Color.TRANSPARENT,11)
                tab.setTextColor(if(tab.isSelected) colors.tint else muted)
            }
        }
        direct.setOnClickListener{if(!direct.isSelected) select(false)}
        inviteTab.setOnClickListener{if(!inviteTab.isSelected) select(true)}
        select(!invitation.isNullOrEmpty())
        link.setText(invitation.orEmpty())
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
        label(page,"任务在远程服务器执行。关闭应用后可重新连接并查看进度。",13f).apply{
            gravity=Gravity.CENTER
            setPadding(dp(12),dp(18),dp(12),dp(8))
        }
    }
    private var documentResult:((Uri)->Unit)?=null
    internal fun document(name:String?=null,result:(Uri)->Unit){
        documentResult=result
        val intent=Intent(if(name==null) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).apply{
            type=if(name==null) "*/*" else "application/octet-stream"
            addCategory(Intent.CATEGORY_OPENABLE)
            if(name!=null) putExtra(Intent.EXTRA_TITLE,name)
        }
        startActivityForResult(intent,2)
    }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==1&&resultCode==RESULT_OK&&::chooseCa.isInitialized){ca=data?.data;chooseCa.text="更换服务器 CA"}
        if(requestCode==2) {
            val callback=documentResult
            documentResult=null
            if(resultCode==RESULT_OK) data?.data?.takeIf{it.scheme=="content"}?.let{uri->callback?.invoke(uri)}
        }
    }
    internal fun poll(client:RemoteHost,sid:String?,initial:Long?=null,events:(JSONArray,Boolean)->Unit){
        var cursor=initial
        var first=true
        fun cycle(){
            val version=pollEpoch
            if(!foreground)return
            val after=cursor
            load({runCatching{
                if(after==null) Pair(client.call("status").getJSONObject("data").getLong("cursor"),JSONArray())
                else {
                    val batch=if(sid==null)
                        client.call("events","after" to after,"wait_ms" to 4000).getJSONArray("data")
                    else client.call("events","session" to sid,"after" to after,"wait_ms" to 900).getJSONArray("data")
                    Pair(if(batch.length()==0)after else batch.getJSONObject(batch.length()-1).getLong("seq"),batch)
                }
            }}){result->
                if(version!=pollEpoch || !foreground) return@load
                result.onSuccess{(next,batch)->
                    if(status.text=="连接中断  ·  正在重试") status.text=""
                    if(first||batch.length()>0)events(batch,first)
                    cursor=next
                    first=false
                }.onFailure{
                    if(it.message=="HTTP 401" || it.message=="HTTP 403"){
                        connection()
                        report(it)
                    } else status.text="连接中断  ·  正在重试"
                }
                page.postDelayed({if(pollEpoch==version)cycle()},if(result.isSuccess)100L else 2500L)
            }
        }
        resumePoll=::cycle
        cycle()
    }
    internal fun review(client:RemoteHost,parent:LinearLayout,id:String,details:String,resolved:()->Unit={}){
        if(details.isEmpty() || role !in listOf("reviewer","maintainer","admin"))return
        val item=card(parent)
        label(item,"待审批",18f)
        val json=runCatching{JSONObject(details)}.getOrNull()
        if(json?.has("before")==true&&json.has("after")){
            label(item,json.optString("path"))
            label(item,"原始内容",14f)
            label(item,if(json.isNull("before"))"（新建）" else json.optString("before")).setTextColor(colors.danger)
            label(item,"修改内容",14f)
            label(item,if(json.isNull("after"))"（删除）" else json.optString("after")).setTextColor(colors.good)
        }else label(item,details)
        for(allow in listOf(false,true)){
            button(item,if(allow)"批准一次" else "拒绝",allow){load({client.call("decide","id" to id,"allow" to allow)}){resolved()}}
        }
    }
    override fun onStart(){super.onStart();foreground=true;resumePoll?.invoke()}
    override fun onStop(){foreground=false;pollEpoch++;super.onStop()}
    override fun onDestroy(){generation++;worker.shutdownNow();super.onDestroy()}
    @Suppress("OVERRIDE_DEPRECATION","DEPRECATION")
    override fun onBackPressed(){navigateBack?.invoke()?:super.onBackPressed()}
}
