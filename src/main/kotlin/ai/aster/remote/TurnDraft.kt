package ai.aster.remote

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal class UserMessage(message:String) : Exception(message)
private const val MAX_BYTES=4*1024*1024
private const val MAX_TEXT=256*1024
internal fun digest(bytes:ByteArray):String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){ "%02x".format(it) }

internal class StagedFile private constructor(
    val name:String, val size:Int, val hash:String, val preview:Bitmap?,
    val excerpt:String, private val encoded:String
) {
    fun upload()=JSONObject().put("name",name).put("base64",encoded).put("sha256",hash)
    companion object {
        fun pick(resolver:ContentResolver,uri:Uri):StagedFile {
            val (name,data)=read(resolver,uri,MAX_BYTES)
            return inspect(name,data)
        }
        fun read(resolver:ContentResolver,uri:Uri,limit:Int):Pair<String,ByteArray> {
            val name=resolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use {
                if(it.moveToFirst()) it.getString(0) else null
            } ?: "attachment"
            val stream=resolver.openInputStream(uri) ?: throw UserMessage("无法打开文件")
            val data=stream.use { source->
                val output=ByteArrayOutputStream()
                val buffer=ByteArray(32768)
                while(true){
                    val count=source.read(buffer)
                    if(count<0) break
                    if(output.size()+count>limit) throw UserMessage("请选择不超过 ${limit/1048576} MiB 的文件")
                    output.write(buffer,0,count)
                }
                output.toByteArray()
            }
            return Pair(name,data)
        }
        fun download(name:String,data:JSONObject):StagedFile {
            val bytes=Base64.decode(data.getString("base64"),Base64.DEFAULT)
            if(digest(bytes)!=data.getString("sha256")) throw UserMessage("文件校验失败")
            return inspect(name,bytes)
        }
        private fun inspect(name:String,bytes:ByteArray):StagedFile{
            if(name.isBlank() || name.toByteArray().size>240 || name in listOf(".","..") ||
                name.any { it=='/' || it=='\\' || it==':' || it.isISOControl() ||
                    it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
                throw UserMessage("请使用较短的文件名，不能包含路径")
            if(bytes.isEmpty() || bytes.size>MAX_BYTES) throw UserMessage("请选择非空文件，最多 4 MiB")
            val options=BitmapFactory.Options().apply{ inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            var preview:Bitmap?=null
            var excerpt=""
            if(options.outMimeType in listOf("image/jpeg","image/png")){
                val w=options.outWidth
                val h=options.outHeight
                if(w !in 1..8192 || h !in 1..8192 || w*h>16777216) throw UserMessage("图片像素超限")
                options.inJustDecodeBounds=false
                options.inSampleSize=1
                while(maxOf(w,h)/options.inSampleSize>480) options.inSampleSize*=2
                preview=BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
                    ?:throw UserMessage("图片无法解码")
            }else{
                if(bytes.size>MAX_TEXT || bytes.contains(0)) throw UserMessage("仅支持 PNG、JPEG 和 256 KiB 以内的 UTF-8 文本")
                excerpt=runCatching { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().take(2600) }
                    .getOrElse { throw UserMessage("请使用 UTF-8 文本或 PNG、JPEG 图片") }
            }
            return StagedFile(name,bytes.size,digest(bytes),preview,excerpt,Base64.encodeToString(bytes,Base64.NO_WRAP))
        }
    }
}

internal data class Note(
    val id:String, val revision:Long, val scope:String, val title:String, val text:String
) {
    fun ref()=JSONObject().put("id",id).put("revision",revision)
    companion object {
        fun from(data:JSONObject)=Note(data.getString("id"),data.getLong("revision"),
            data.getString("scope"),data.getString("title"),data.getString("text"))
    }
}

// The same immutable request can be retried after a connection interruption.
internal data class TurnRequest(
    val id:String, val text:String, val files:List<StagedFile>, val memories:List<Note>, val steerTask:String?=null
){
    fun send(client:RemoteHost,session:String):JSONObject {
        if(text.isBlank() || text.toByteArray().size>65536) throw UserMessage("任务内容须在 1 到 65536 字节之间")
        if(steerTask!=null) {
            if(files.isNotEmpty() || memories.isNotEmpty())throw UserMessage("带附件或记忆的任务请加入队列")
            if(text.toByteArray().size>16384)throw UserMessage("补充指令最多 16 KiB")
            return client.call("steer","session" to session,"task" to steerTask,"id" to id,"text" to text)
        }
        if(files.isEmpty() && memories.isEmpty()) return client.call("submit",
            "session" to session,"id" to id,"prompt" to text)
        return client.call("compose","session" to session,"id" to id, "prompt" to text,
            "files" to JSONArray().apply{ files.forEach{put(it.upload())} },
            "memories" to JSONArray().apply{ memories.forEach{put(it.ref())} })
    }
}
internal class TurnDraft {
    var text=""
    val files=mutableListOf<StagedFile>()
    val memories=mutableListOf<Note>()
    private var pending:TurnRequest?=null
    fun attach(file:StagedFile) {
        if(files.any{it.hash==file.hash && it.name==file.name}) return
        if(files.size>=8 || files.sumOf{it.size}+file.size>MAX_BYTES) throw UserMessage("最多 8 个文件，共 4 MiB")
        if(file.preview==null && files.filter{it.preview==null}.sumOf{it.size}+file.size>MAX_TEXT)
            throw UserMessage("文本合计上限 256 KiB")
        files+=file
    }
    fun request(steerTask:String?=null):TurnRequest {
        val current=pending
        if(current!=null && current.steerTask==steerTask && current.text==text && current.files==files && current.memories==memories) return current
        return TurnRequest(UUID.randomUUID().toString(),text,files.toList(),memories.toList(),steerTask).also{pending=it}
    }
    fun accept(request:TurnRequest) {
        if(request!=pending)return
        if(request.text==text) text=""
        if(request.files==files) files.clear()
        if(request.memories==memories) memories.clear()
        pending=null
    }
}
