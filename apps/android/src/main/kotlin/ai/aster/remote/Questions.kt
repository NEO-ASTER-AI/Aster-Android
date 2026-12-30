package ai.aster.remote

import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

private fun JSONArray.rows()=(0 until length()).map { getJSONObject(it) }
private fun JSONArray.strings()=(0 until length()).map { getString(it) }
private fun JSONObject.limit(key:String)=if(isNull(key)) null else getDouble(key)

internal data class QuestionOption(val value:String,val title:String,val hint:String="")

internal class QuestionField(private val wire:JSONObject) {
    val label=wire.getString("label")
    val key=wire.getString("key")
    val hint=wire.getString("description")
    val kind=wire.getString("kind")
    val required=wire.getBoolean("required")
    val custom=wire.optBoolean("free_text")
    val values=wire.getJSONArray("initial").strings().toMutableList()
    val options=when(kind){
        "boolean"->listOf(QuestionOption("true","是"),QuestionOption("false","否"))
        else->wire.getJSONArray("options").rows().map{
            QuestionOption(it.getString("value"),it.getString("label"),it.getString("hint"))
        }
    }
    private val low=wire.limit("min")
    private val high=wire.limit("max")
    val range:String get(){
        val unit=when(kind){"text"->" 字";"multi"->" 项";else->""}
        fun Double.pretty()=toString().removeSuffix(".0")
        return when{
            low!=null&&high!=null->"${low.pretty()} – ${high.pretty()}$unit"
            low!=null->"至少 ${low.pretty()}$unit"
            high!=null->"最多 ${high.pretty()}$unit"
            kind=="multi"->"可多选"
            else->""
        }
    }
    fun set(text:String){
        values.clear()
        if(text.isNotEmpty())values.add(text)
    }
    fun choose(option:QuestionOption){
        if(values.remove(option.value))return
        if(kind!="multi")values.clear()
        values.add(option.value)
    }
    private fun inRange(n:Double)=n.isFinite() && (low==null||low<=n) && (high==null||n<=high)
    fun valid():Boolean{
        if(values.isEmpty())return !required
        if(values.size>32 || (kind!="multi" && values.size!=1) ||
            values.any{it.isBlank()||it.toByteArray().size>4096})return false
        val v=values.first()
        return when(kind){
            "boolean","select","multi"->inRange(values.size.toDouble()) &&
                values.all { x-> custom || options.any{it.value==x} }
            "text"->inRange(v.codePointCount(0,v.length).toDouble())
            "integer"->v.toLongOrNull()?.let{ it in -9007199254740991L..9007199254740991L && inRange(it.toDouble()) }==true
            "number"->v.toDoubleOrNull()?.let(::inRange)==true
            else->false
        }
    }
}

internal class QuestionDraft(val session:String,val task:String,q:JSONObject){
    val id=q.getString("id")
    val agent=q.getString("agent")
    val message=q.getJSONObject("form").getString("message")
    val fields=q.getJSONObject("form").getJSONArray("fields").rows().map(::QuestionField)
    fun payload()=JSONObject().also { values->
        fields.filter{it.values.isNotEmpty()}.forEach{values.put(it.key,JSONArray(it.values))}
    }
    fun valid()=fields.all{it.valid()} && payload().toString().toByteArray().size<=16384
}

internal fun JSONObject.pending()=optJSONArray("questions")?.rows().orEmpty().filter{it.getString("state")=="pending"}

internal fun MainActivity.pendingQuestion(client:RemoteHost,parent:LinearLayout,session:String,name:String,history:JSONArray){
    val task=history.rows().firstOrNull{it.pending().isNotEmpty()}
    val request=task?.pending()?.firstOrNull()
    val key=request?.getString("id")
    client.questionDrafts.entries.removeAll{it.value.session==session && it.key!=key}
    if(task==null||request==null||key==null||role=="viewer")return
    val draft=client.questionDrafts.getOrPut(key){QuestionDraft(session,task.getString("id"),request)}
    val block=card(parent)
    label(block,draft.agent+"  ·  等待回答",14f).setTextColor(colors.warning)
    label(block,draft.message,18f).apply{ maxLines=3 }
    button(block,"查看问题",true){questionPage(client,draft){thread(client,session,name)}}
}

internal fun MainActivity.questionReceipts(turn:JSONObject,parent:LinearLayout) {
    for(item in turn.optJSONArray("questions")?.rows().orEmpty()){
        val state=when(item.getString("state")){
            "accepted"->"已回答"
            "declined"->"已拒绝回答"
            "cancelled"->"已取消提问"
            "pending"->continue
            else->"问题已失效"
        }
        label(parent,state+"  ·  "+item.getJSONObject("form").getString("message"),14f).apply{
            maxLines=2
            if(state=="已回答")setTextColor(colors.good)
        }
    }
}

private fun MainActivity.questionPage(client:RemoteHost,draft:QuestionDraft,back:()->Unit){
    change("回答问题",back)
    val title=card()
    label(title,draft.agent+"  ·  正在等待",14f).setTextColor(colors.warning)
    label(title,draft.message,20f)
    val footer=card(dock)
    label(footer,"回答将发送给该 Agent，请勿填写密码或密钥。",12f)
    val actions=row(footer)
    val decline=small(actions,"拒绝"){}
    val cancel=small(actions,"取消提问"){}
    val send=button(actions,"发送回答",true){}.apply{flex(6)}
    var busy=false
    fun update(){
        decline.isEnabled=!busy
        cancel.isEnabled=!busy
        send.isEnabled=!busy && draft.valid()
        send.alpha=if(send.isEnabled)1f else .45f
    }
    fun finish(){
        client.questionDrafts.remove(draft.id)
        back()
    }
    fun respond(action:String){
        if(busy || (action=="accept" && !draft.valid()))return
        val answers=if(action=="accept")draft.payload() else JSONObject()
        busy=true
        update()
        load({
            client.call("answer_question","session" to draft.session,"task" to draft.task,
                "id" to draft.id,"action" to action,"values" to answers)
        },{failure->
            busy=false
            update()
            if(failure.message=="HTTP 400")status.text="请核对问题状态、填写范围并移除敏感内容" else report(failure)
        }){finish()}
    }
    decline.setOnClickListener{respond("decline")}
    cancel.setOnClickListener{respond("cancel")}
    send.setOnClickListener{respond("accept")}
    draft.fields.forEachIndexed{index,f->
        val block=card()
        val meta=listOf("第 ${index+1} 项", if(f.required)"必填" else "选填",f.range)
        label(block,meta.filter{it.isNotEmpty()}.joinToString("  ·  "),13f).setTextColor(colors.tint)
        label(block,f.label,18f)
        if(f.hint.isNotBlank())label(block,f.hint,14f)
        val options=mutableListOf<Pair<QuestionOption,Button>>()
        var input:EditText?=null
        fun refresh(){
            for((opt,button) in options){
                val selected=opt.value in f.values
                button.isSelected=selected
                button.background=round(if(selected)colors.soft else colors.surface,12).apply{
                    setStroke(dp(1),if(selected)this@questionPage.colors.tint else this@questionPage.colors.edge)
                }
                button.setTextColor(if(selected)colors.tint else navy)
                button.text=(if(selected)"✓   " else "")+opt.title
            }
            update()
        }
        for(opt in f.options){
            val option=button(block,opt.title){
                input?.text?.clear()
                f.choose(opt)
                refresh()
            }
            options.add(opt to option)
            if(opt.title!=opt.value && f.kind!="boolean")label(block,opt.value,12f)
            if(opt.hint.isNotBlank())label(block,opt.hint,13f)
        }
        if(f.options.isEmpty()||f.custom) {
            val hint=when(f.kind){"integer"->"填写整数";"number"->"填写数字";else->if(f.custom)"其他答案" else "填写回答"}
            input=field(block,hint).apply {
                importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                setText(f.values.firstOrNull{v->f.options.none{it.value==v}}.orEmpty())
                observe{f.set(it);refresh()}
            }
        }
        refresh()
    }
    update()
    // Reconnects and another device's answer must not resurrect a stale form.
    poll(client,draft.session){_,_->
        load({client.call("history","session" to draft.session).getJSONArray("data")}){history->
            if(history.rows().none{it.getString("id")==draft.task && it.pending().any{q->q.getString("id")==draft.id}}){
                finish()
            }
        }
    }
}
