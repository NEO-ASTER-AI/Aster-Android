package ai.aster.remote

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.json.JSONObject

internal fun MainActivity.terminals(client:RemoteHost,id:String){
    change("终端"){workspace(client,id)}
    small(toolbar,"刷新"){terminals(client,id)}
    button(dock,"新建终端",true){
        load({client.workspace(id,"open_terminal","rows" to 24,"cols" to 80)}){terminal(client,id,it.getString("data"))}
    }
    load({client.workspace(id,"terminals").getJSONArray("data")}){items->
        label(page,"${items.length()} 个活动终端",17f)
        if(items.length()==0)label(page,"新终端将使用此会话的工作目录。",14f)
        for(i in 0 until items.length()){
            val term=items.getString(i)
            button(page,"连接  ·  "+term.take(8)){terminal(client,id,term)}
        }
    }
}

private fun MainActivity.terminal(client:RemoteHost,id:String,term:String) {
    change("终端  ·  "+term.take(8)){terminals(client,id)}
    val detail=label(page,"正在连接…",13f)
    val tools=row(page)
    val viewport=HorizontalScrollView(this)
    val screen=TextView(this).apply {
        setTextIsSelectable(true)
        textSize=13f
        typeface=Typeface.MONOSPACE
        setTextColor(Color.rgb(208,231,246))
        setHorizontallyScrolling(true)
        setPadding(dp(12),dp(14),dp(12),dp(14))
        gravity=Gravity.TOP
    }
    viewport.setBackgroundColor(Color.rgb(12,22,39))
    viewport.isFillViewport=true
    viewport.addView(screen)
    page.addView(viewport,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)})
    val command=row(dock)
    val input=field(command,"终端输入").apply{
        setSingleLine()
        imeOptions=EditorInfo.IME_ACTION_SEND
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        flex()
    }
    var closed=false
    var sending=false
    var loading=false
    var pending=false
    fun send(data:String,success:()->Unit={}){
        if(closed || sending)return
        sending=true
        load({client.workspace(id,"input","id" to term,"data" to data)},{e->
            sending=false
            report(e)
        }){sending=false;success()}
    }
    fun submit(){
        val text=input.text.toString()
        send(text+"\r"){if(input.text.toString()==text) input.text.clear()}
    }
    small(command,"发送",::submit)
    input.setOnEditorActionListener { _, action, _ ->
        if(action==EditorInfo.IME_ACTION_SEND){submit();true}else false
    }
    val keys=HorizontalScrollView(this)
    val strip=LinearLayout(this)
    strip.setPadding(0,dp(6),0,dp(8))
    keys.addView(strip)
    dock.addView(keys,0)
    for((name,data) in listOf("Ctrl+C" to "\u0003","Tab" to "\t","Esc" to "\u001b",
        "↑" to "\u001b[A","↓" to "\u001b[B","←" to "\u001b[D","→" to "\u001b[C",
        "⌫" to "\u007f","Ctrl+D" to "\u0004","Ctrl+L" to "\u000c")){
        small(strip,name){send(data)}
    }
    fun render(now:JSONObject){
        val lines=now.getJSONArray("lines")
        val position=now.optJSONArray("cursor")
        val cursor=if(position==null)"" else "   ·   行 ${position.getInt(0)+1} 列 ${position.getInt(1)+1}"
        detail.text="${now.getInt("cols")} × ${now.getInt("rows")}$cursor"
        screen.text=(0 until lines.length()).joinToString("\n"){lines.getString(it)}
        screen.minWidth=(screen.paint.measureText("M")*now.getInt("cols")).toInt()+dp(24)
    }
    fun refresh(){
        if(closed)return
        if(loading){pending=true;return}
        loading=true
        load({client.workspace(id,"terminal_screen","id" to term).getJSONObject("data")},{error->
            loading=false
            if(!closed)report(error)
        }){now->
            loading=false
            if(!closed)render(now)
            if(pending){pending=false;refresh()}
        }
    }
    small(tools,"刷新"){refresh()}.flex()
    small(tools,"尺寸"){
        val sizes=listOf(40 to 18,64 to 20,80 to 24,100 to 32,120 to 42)
        AlertDialog.Builder(this).setTitle("修改远程终端尺寸")
            .setItems(sizes.map{"${it.first} × ${it.second}"}.toTypedArray()){_,i->
                val (cols,rows)=sizes[i]
                load({client.workspace(id,"resize","id" to term,"rows" to rows,"cols" to cols)}){refresh()}
            }.show()
    }.flex(6)
    small(tools,"关闭"){
        AlertDialog.Builder(this).setTitle("终止远程终端？").setMessage("其他连接到此终端的设备也会断开。返回上一页可保留终端。")
            .setNegativeButton("取消",null).setPositiveButton("终止"){_,_->
                load({client.workspace(id,"close_terminal","id" to term)}){terminals(client,id)}
            }.show()
    }.apply{flex(6);setTextColor(colors.danger)}
    load({client.workspace(id,"terminal_screen","id" to term).getJSONObject("data")}){now->
        render(now)
        poll(client,id,now.getLong("after")){events,_->
            var redraw=false
            for(i in 0 until events.length()){
                val event=events.getJSONObject(i)
                val kind=event.getString("kind")
                if(!kind.startsWith("Terminal"))continue
                val payload=JSONObject(event.getString("text"))
                if(payload.optString("id")!=term)continue
                if(kind=="TerminalClosed"){
                    closed=true
                    detail.text="终端已退出"
                    dock.removeAllViews()
                    tools.removeAllViews()
                }else redraw=true
            }
            if(redraw)refresh()
        }
    }
}
