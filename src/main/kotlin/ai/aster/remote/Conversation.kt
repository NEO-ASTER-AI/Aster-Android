package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.*
import android.view.Gravity
import android.view.View
import android.widget.*
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

private data class Timeline(val turns:JSONArray, val approvals:JSONArray)

// Rich text is rendered with native spans. Inline HTML stays inert text.
private fun MainActivity.richText(source:String):CharSequence {
    val result=SpannableStringBuilder()
    var fence=false
    fun span(value:Any,start:Int,end:Int=result.length){
        if(end>start)result.setSpan(value,start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val inline=Regex("\\*\\*([^*\\n]+)\\*\\*|`([^`\\n]+)`")
    for(line in source.take(32768).lineSequence()){
        val offset=result.length
        val raw=line.trimStart()
        if(raw.startsWith("```")){
            fence=!fence
            if(fence){
                result.append(raw.drop(3).ifBlank{"代码"}).append('\n')
                span(ForegroundColorSpan(colors.tint),offset)
            }
            continue
        }
        if(fence){
            result.append(line).append('\n')
            span(TypefaceSpan("monospace"),offset)
            span(BackgroundColorSpan(colors.field),offset)
            if(raw.startsWith("#") || raw.startsWith("//"))span(ForegroundColorSpan(muted),offset)
        }else{
            val heading=line.startsWith("#") && line.dropWhile{it=='#'}.startsWith(" ")
            val value=when{
                heading->line.trimStart('#',' ')
                line.startsWith("- ")->"• "+line.drop(2)
                else->line
            }
            var at=0
            for(match in inline.findAll(value)){
                result.append(value.substring(at,match.range.first))
                val i=result.length
                if(match.groups[1]!=null){
                    result.append(match.groupValues[1])
                    span(StyleSpan(Typeface.BOLD),i)
                }else{
                    result.append(match.groupValues[2])
                    span(TypefaceSpan("monospace"),i)
                    span(ForegroundColorSpan(colors.tint),i)
                }
                at=match.range.last+1
            }
            result.append(value.substring(at)).append('\n')
            if(heading){
                span(StyleSpan(Typeface.BOLD),offset)
                span(RelativeSizeSpan(1.15f),offset)
            }
        }
    }
    if(source.length>32768)result.append("长回复已折叠，完整内容保留在服务器。")
    return result
}

internal fun MainActivity.thread(client:RemoteHost,id:String,name:String="对话"){
    change(name){sessions(client)}
    small(toolbar,"工作区"){workspace(client,id)}
    val draft=client.drafts.getOrPut(id){TurnDraft()}
    val top=stack()
    val turns=stack()
    page.addView(top)
    page.addView(turns)
    if(role!="viewer") compose(client,id,draft)
    var first=true
    var busy=false
    var retry=false
    var count=30
    var mostRecent:Timeline?=null
    fun display(snapshot:Timeline){
        val history=snapshot.turns
        val approvals=snapshot.approvals
        val bottom=first || !scroll.canScrollVertically(1)
        val position=scroll.scrollY
        first=false
        top.removeAllViews()
        turns.removeAllViews()
        for(i in 0 until approvals.length()){
            val item=approvals.getJSONObject(i)
            if(item.getString("state")=="pending") review(client,top,item.getString("id"),item.getString("details"))
        }
        if(history.length()>count) button(top,"加载更早的消息"){
            count+=30
            mostRecent?.let{ display(it) }
            scroll.scrollTo(0,0)
        }
        if(history.length()==0){
            label(turns,"开始新的任务",21f).apply{gravity=Gravity.CENTER;setPadding(0,dp(54),0,dp(6))}
            label(turns,"发送目标，或引用文件和项目记忆。",14f).gravity=Gravity.CENTER
        }
        for(i in maxOf(0,history.length()-count) until history.length()){
            val turn=history.getJSONObject(i)
            val question=card(turns)
            question.background=round(colors.soft,18)
            (question.layoutParams as LinearLayout.LayoutParams).marginStart=dp(20)
            label(question,"你",13f).setTextColor(colors.tint)
            label(question,turn.getString("prompt"),16f)
            val files=turn.optJSONArray("files")?:JSONArray()
            val memories=turn.optJSONArray("memories")?.length()?:0
            if(memories>0)label(question,"已引用 $memories 条记忆",13f)
            for(n in 0 until files.length()) {
                val item=files.getJSONObject(n)
                val label=item.getString("name")
                button(question,"下载  ·  $label"){
                    document(label){ uri->
                        load({
                            val blob=client.call("attachment","session" to id,"task" to turn.getString("id"),"index" to n).getJSONObject("data")
                            val bytes=Base64.decode(blob.getString("base64"),Base64.DEFAULT)
                            if(digest(bytes)!=item.getString("sha256") || blob.getString("sha256")!=item.getString("sha256"))
                                throw UserMessage("附件校验失败")
                            requireNotNull(contentResolver.openOutputStream(uri,"wt")).use{it.write(bytes)}
                        }){ Toast.makeText(this,"已保存附件",Toast.LENGTH_SHORT).show() }
                    }
                }
            }
            val answer=card(turns)
            val heading=row(answer)
            heading.addView(ImageView(this).apply{setImageResource(applicationInfo.icon)},
                LinearLayout.LayoutParams(dp(25),dp(25)))
            label(heading,"Agent",17f).apply{ setTypeface(typeface,Typeface.BOLD);flex(8) }
            val state=turn.getString("state")
            label(heading,stateName(state),13f).apply{
                layoutParams=LinearLayout.LayoutParams(-2,-2)
                setTextColor(when(state){"completed"->colors.good;"failed"->colors.danger;else->colors.tint})
            }
            val output=turn.getString("output")
            if(output.isNotEmpty()) label(answer,"",15f).text=richText(output)
            if(!turn.isNull("error")) label(answer,turn.getString("error")).setTextColor(colors.danger)
            if(role!="viewer" && state in listOf("queued","running")){
                val commands=row(answer)
                val task=turn.getString("id")
                if(state=="queued"){
                    small(commands,"编辑"){promptDialog("修改排队任务","任务内容",turn.getString("prompt")){value->
                        load({client.call("edit_queued","id" to task,"prompt" to value)}){}
                    }}
                    small(commands,"优先"){load({client.call("prioritize","id" to task,"interrupt" to false)}){}}
                }
                small(commands,"停止"){load({client.call("cancel","id" to task)}){}}
            }
            if(!turn.isNull("approval")&&!turn.isNull("approval_details"))
                review(client,answer,turn.getString("approval"),turn.getString("approval_details"))
        }
        if(top.childCount==0 && bottom) scroll.post{ scroll.scrollTo(0,page.height) }
        else scroll.post { scroll.scrollTo(0,position) }
    }
    fun refresh(){
        if(busy) {retry=true;return}
        busy=true
        load({
            Timeline(client.call("history","session" to id).getJSONArray("data"),
                client.call("approvals","session" to id).getJSONArray("data"))
        },{error->
            busy=false
            report(error)
            val version=generation
            page.postDelayed({if(version==generation)refresh()},2500)
        }) {current->
            busy=false
            mostRecent=current
            display(current)
            if(retry){retry=false;refresh()}
        }
    }
    poll(client,id){_,_->refresh()}
}

private fun MainActivity.compose(client:RemoteHost,id:String,draft:TurnDraft) {
    val box=card(dock)
    val refs=row(box)
    val text=field(box,"输入任务…").apply{
        maxLines=5
        setText(draft.text)
        setSelection(length())
        observe { draft.text=it }
    }
    fun changed(){
        refs.removeAllViews()
        val size=draft.memories.size+draft.files.size
        if(size==0)return
        label(refs,"${draft.files.size} 个文件   ·   ${draft.memories.size} 条记忆",13f).flex()
        small(refs,"预览"){contextPreview(draft){changed()}}
    }
    changed()
    val controls=row(box)
    controls.setPadding(0,dp(9),0,0)
    small(controls,"附件"){
        document{uri->
            load({StagedFile.pick(contentResolver,uri)}){file->
                runCatching{draft.attach(file)}.onFailure(::report)
                changed()
            }
        }
    }
    small(controls,"记忆库"){library(client,id,draft){changed()}}
    val space=View(this)
    controls.addView(space)
    space.flex()
    var busy=false
    lateinit var send:Button
    send=button(controls,"发送",true){
        if(busy || text.text.isBlank())return@button
        val request=draft.request()
        busy=true
        send.isEnabled=false
        load({request.send(client,id)},{error->
            busy=false
            send.isEnabled=true
            report(error)
        }){
            draft.accept(request)
            if(text.text.toString()==request.text) text.text.clear()
            status.text=""
            changed()
            busy=false
            send.isEnabled=true
            scroll.post { scroll.scrollTo(0,page.height) }
        }
    }.apply{layoutParams=LinearLayout.LayoutParams(-2,-2)}
}
