package ai.aster.remote

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

internal class Palette(context: Context) {
    val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    private fun color(light: String, dark: String) = Color.parseColor(if (night) dark else light)
    val background = color("#F5F7FC", "#10141E")
    val surface = color("#FFFFFF", "#1B2231")
    val primary = color("#1B2437", "#E8EDF7")
    val muted = color("#5D6C84", "#ABBCD4")
    val tint = color("#394CC2", "#B9C9FF")
    val accent = color("#465CDD", "#9AAFFF")
    val onAccent = color("#FFFFFF", "#12203B")
    val soft = color("#E9EDFF", "#29375B")
    val field = color("#F6F8FD", "#141B28")
    val edge = color("#DEE4EF", "#35405A")
    val good = color("#07735F", "#72E3C6")
    val danger = color("#AB2546", "#FF9AA9")
    val warning = color("#96520A", "#FFCD82")
}

// The orbit motif is drawn in device pixels, so it stays crisp on large displays.
internal class AsterBanner(context: Context, private val backdrop:Boolean=false) : View(context) {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mark = Path()
    private val sky = Color.rgb(136,172,255)
    private val mint = Color.rgb(121,244,217)
    private val density = resources.displayMetrics.density
    private val typeScale = resources.configuration.fontScale.coerceIn(0.9f,1.3f)
    private var gradient: Shader? = null

    init { if (!backdrop) contentDescription="Aster，连接远程工作区" }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int) {
        gradient = LinearGradient(0f,0f,w.toFloat(),h.toFloat(),
            Color.rgb(15,29,53), Color.rgb(30,54,97),Shader.TileMode.CLAMP)
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val w=width/density
        val h=height/density
        brush.shader=gradient
        brush.style=Paint.Style.FILL
        canvas.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),23*density,23*density,brush)
        brush.shader=null
        canvas.save()
        canvas.scale(density,density)
        canvas.save()
        if(backdrop) {
            canvas.translate(w-49,42f)
            canvas.scale(.64f,.64f)
        } else canvas.translate(w-72,h*.5f)
        brush.strokeWidth=0.9f
        brush.style=Paint.Style.STROKE
        for (i in 0..2) {
            brush.color=Color.argb(65-i*14,144,203,255)
            canvas.drawCircle(0f,0f,37f+i*10,brush)
        }
        for (angle in listOf(28f,-28f)) {
            canvas.save()
            canvas.rotate(angle)
            brush.color=Color.argb(110,118,211,235)
            canvas.drawOval(-65f,-26f,65f,26f,brush)
            brush.style=Paint.Style.FILL
            brush.color=if(angle>0) mint else sky
            canvas.drawCircle(-60f,10f,2.4f,brush)
            canvas.restore()
            brush.style=Paint.Style.STROKE
        }
        brush.style=Paint.Style.FILL
        for (index in 0..7){
            val a=Math.PI*index/4
            val c=cos(a).toFloat()
            val s=sin(a).toFloat()
            mark.reset()
            mark.moveTo(5*c,5*s)
            mark.lineTo(14*c-5*s,14*s+5*c)
            mark.lineTo(26*c,26*s)
            mark.lineTo(14*c+5*s,14*s-5*c)
            mark.close()
            brush.color=if(index%2==0) mint else sky
            canvas.drawPath(mark,brush)
        }
        brush.color=Color.WHITE
        canvas.drawCircle(0f,0f,3f,brush)
        canvas.restore()
        if(backdrop){canvas.restore();return}
        brush.typeface=Typeface.create("sans-serif",Typeface.BOLD)
        brush.textSize=29*typeScale
        canvas.drawText("Aster",21f,h*.5f+1,brush)
        brush.typeface=Typeface.DEFAULT
        brush.textSize=13*typeScale
        brush.color=Color.rgb(192,210,239)
        canvas.drawText(if(w<316f)"连接工作区" else "连接远程工作区",22f,h*.5f+26,brush)
        canvas.restore()
    }
}

internal fun stateName(state: String) = when (state) {
    "completed" -> "已完成"
    "queued" -> "排队中"
    "running" -> "执行中"
    "cancelling" -> "正在停止"
    "cancelled" -> "已取消"
    "failed" -> "失败"
    "interrupted" -> "已中断"
    "approved" -> "已批准"
    "rejected" -> "已拒绝"
    "pending" -> "待审批"
    "question" -> "等待回答"
    "answered" -> "已回答"
    "approval" -> "待审批"
    "ready" -> "已就绪"
    "idle" -> "就绪"
    else -> state
}

internal fun roleName(role: String) = when(role) {
    "admin" -> "管理员"
    "maintainer" -> "维护者"
    "reviewer" -> "审批人"
    "operator" -> "操作员"
    else -> "只读"
}
