package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Typeface
import android.view.View
import android.widget.*
import org.json.JSONObject

private fun scopeName(scope:String)=when(scope) {
    "session" -> "此会话"
    "project" -> "同项目"
    "host" -> "整台主机"
    else -> scope
}

private fun MainActivity.dialogContent()=stack().apply {
    setPadding(dp(20),dp(6),dp(20),dp(12))
}

internal fun MainActivity.contextPreview(draft:TurnDraft,changed:()->Unit) {
    val body=dialogContent()
    val dialog=AlertDialog.Builder(this).setTitle("本次任务的上下文")
        .setView(ScrollView(this).apply{addView(body)})
        .setPositiveButton("完成",null).show()
    fun render(){
        body.removeAllViews()
        if(draft.files.isEmpty() && draft.memories.isEmpty()){dialog.dismiss();return}
        label(body,"内容会传给 Agent。请先移除敏感信息。",14f)
        for(file in draft.files) {
            val box=card(body)
            label(box,file.name,17f)
            label(box,"${file.size} 字节  ·  SHA-256  ${file.hash.take(12)}…",13f)
            if(file.preview!=null) box.addView(ImageView(this).apply{
                adjustViewBounds=true
                setImageBitmap(file.preview)
                contentDescription=file.name
            },LinearLayout.LayoutParams(-1,-2))
            else label(box,file.excerpt,14f).typeface=Typeface.MONOSPACE
            button(box,"移除附件"){draft.files.remove(file);changed();render()}
        }
        for(note in draft.memories){
            val box=card(body)
            label(box,note.title,17f)
            label(box,"${scopeName(note.scope)}  ·  v${note.revision}",13f)
            label(box,note.text)
            button(box,"取消引用"){draft.memories.remove(note);changed();render()}
        }
    }
    render()
}

private fun MainActivity.editMemory(client:RemoteHost,id:String,note:Note?,saved:(Note)->Unit) {
    val body=dialogContent()
    val scopes=when{
        note!=null->listOf(note.scope)
        role in listOf("maintainer","admin")->listOf("session","project","host")
        else->listOf("session")
    }
    label(body,"可见范围",14f)
    val picker=Spinner(this)
    picker.adapter=ArrayAdapter(this,android.R.layout.simple_spinner_dropdown_item,scopes.map(::scopeName))
    picker.isEnabled=scopes.size>1
    body.addView(picker,LinearLayout.LayoutParams(-1,dp(48)))
    val title=field(body,"标题").apply { setSingleLine();setText(note?.title.orEmpty()) }
    val text=field(body,"写下约定或偏好").apply{ minLines=4;maxLines=10;setText(note?.text.orEmpty()) }
    val notice=label(body,"请勿写入密码、访问令牌或其他凭据。",13f)
    val dialog=AlertDialog.Builder(this).setTitle(if(note==null)"新建记忆" else "编辑记忆")
        .setView(ScrollView(this).apply{addView(body)})
        .setNegativeButton("取消",null).setPositiveButton("保存",null).show()
    val save=dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    save.setOnClickListener{
        val name=title.text.toString().trim()
        val content=text.text.toString().trim()
        val scope=scopes[picker.selectedItemPosition]
        notice.setTextColor(colors.danger)
        if(name.isEmpty() || name.toByteArray().size>160 || content.isEmpty() || content.toByteArray().size>4096){
            notice.text="请输入标题和内容。标题上限 160 字节，内容上限 4096 字节。"
            return@setOnClickListener
        }
        save.isEnabled=false
        val args=mutableListOf<Pair<String,Any>>("title" to name,"text" to content,"scope" to scope)
        if(note!=null)args.add("previous" to note.ref())
        load({Note.from(client.memory(id,"save",*args.toTypedArray()).getJSONObject("data"))},{
            notice.text="保存失败，请检查网络、版本冲突或敏感内容。"
            save.isEnabled=true
        }){current->dialog.dismiss();saved(current)}
    }
}

internal fun MainActivity.library(client:RemoteHost,id:String,draft:TurnDraft,changed:()->Unit) {
    val body=dialogContent()
    val search=field(body,"搜索记忆").apply{setSingleLine()}
    val actions=row(body)
    val notice=label(body,"",13f)
    val results=stack()
    body.addView(results)
    val dialog=AlertDialog.Builder(this).setTitle("记忆库")
        .setView(ScrollView(this).apply{addView(body)})
        .setPositiveButton("完成",null).show()
    var deleted=false
    var sequence=0
    fun removeRef(note:Note) {
        if(draft.memories.removeAll{it.id==note.id})changed()
    }
    fun refresh(){
        val version=++sequence
        val trash=deleted
        val q=search.text.toString().trim()
        notice.text="正在同步…"
        results.removeAllViews()
        load({
            val items=client.memory(id,"list","query" to q,"deleted" to trash).getJSONArray("data")
            List(items.length()){Note.from(items.getJSONObject(it))}
        },{
            if(sequence==version && dialog.isShowing)notice.text="未能读取记忆库"
        }){notes->
            if(!dialog.isShowing || version!=sequence)return@load
            notice.text=when{
                notes.isEmpty()->"暂无匹配的记忆"
                trash->"最近删除"
                else->"仅将选中的版本发送到当前任务。"
            }
            for(note in notes){
                val group=card(results)
                label(group,note.title,17f)
                label(group,"${scopeName(note.scope)}  ·  v${note.revision}",13f)
                label(group,note.text)
                if(!trash) {
                    val selected=draft.memories.contains(note)
                    button(group,if(selected)"取消引用" else "引用此版本",!selected) {
                        removeRef(note)
                        if(!selected){
                            if(draft.memories.size>=12){notice.text="最多引用 12 条记忆";return@button}
                            draft.memories+=note
                            changed()
                        }
                        refresh()
                    }
                }
                if(note.scope!="session" && role !in listOf("admin","maintainer"))continue
                fun mutate(op:String){
                    load({client.memory(id,op,"scope" to note.scope,"previous" to note.ref())},{
                        notice.text="操作失败，请刷新后核对版本。"
                    }){
                        removeRef(note)
                        if(dialog.isShowing)refresh()
                    }
                }
                val tools=row(group).apply {setPadding(0,dp(8),0,0)}
                if(!trash){
                    small(tools,"编辑"){ editMemory(client,id,note){ removeRef(it);if(dialog.isShowing)refresh() } }.flex()
                    small(tools,"删除"){
                        AlertDialog.Builder(this).setTitle("移入回收站？").setMessage(note.title)
                            .setNegativeButton("取消",null).setPositiveButton("删除"){_,_->mutate("remove")}.show()
                    }.flex(4)
                }
                if(note.revision>1)small(tools,if(trash)"还原" else "撤销"){
                    AlertDialog.Builder(this).setTitle("恢复到上个版本？").setMessage(note.title)
                        .setNegativeButton("取消",null).setPositiveButton("确定"){_,_->mutate("undo")}.show()
                }.flex(4)
            }
        }
    }
    actions.setPadding(0,dp(8),0,0)
    small(actions,"新建"){editMemory(client,id,null){if(dialog.isShowing)refresh()}}.flex()
    lateinit var trash:Button
    trash=small(actions,"回收站"){
        deleted=!deleted
        trash.text=if(deleted)"全部记忆" else "回收站"
        refresh()
    }.apply{flex(4)}
    small(actions,"刷新"){refresh()}.flex(4)
    search.observe{
        val scheduled=++sequence
        search.postDelayed({if(scheduled==sequence && dialog.isShowing)refresh()},320)
    }
    refresh()
}
