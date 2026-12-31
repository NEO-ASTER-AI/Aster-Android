package ai.aster.remote

import android.app.AlertDialog
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Duration
import java.util.UUID
import org.json.JSONObject
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [35], qualifiers = "w390dp-h844dp-mdpi")
class RemoteUiTest {
    private lateinit var app:MainActivity
    private val main get() = shadowOf(Looper.getMainLooper())

    private fun dialog():AlertDialog? = ShadowAlertDialog.getLatestAlertDialog()?.takeIf { it.isShowing }

    private fun View.shown():Sequence<View> = sequence {
        if (visibility != View.VISIBLE) return@sequence
        yield(this@shown)
        if (this@shown is ViewGroup) for(i in 0 until childCount) yieldAll(getChildAt(i).shown())
    }
    private fun views() = (dialog()?.window ?: app.window).decorView.shown()

    private fun until(what:String, condition:()->Boolean) {
        val deadline = System.nanoTime() + 12_000_000_000L
        while (System.nanoTime() < deadline) {
            main.idleFor(Duration.ofMillis(25))
            if (condition()) return
            Thread.sleep(18)
        }
        // Never include field values or the credential in assertion output.
        val buttons = views().filterIsInstance<Button>().map { it.text.toString() }.toList()
        fail("Timed out waiting for $what, actions=$buttons, status=" + app.status.text)
    }

    private fun field(index:Int=0):EditText {
        until("editable field") { views().filterIsInstance<EditText>().count() > index }
        return views().filterIsInstance<EditText>().elementAt(index)
    }
    private fun waitFor(label:String) {
        until(label) { views().filterIsInstance<TextView>().any { it.text.toString()==label } }
    }
    private fun action(label:String):Button {
        until(label) { views().filterIsInstance<Button>().any { it.text.toString()==label && it.isEnabled } }
        return views().filterIsInstance<Button>().first { it.text.toString()==label && it.isEnabled }
    }
    private fun click(label:String) {
        assertTrue(label,action(label).performClick())
        main.idle()
    }

    private fun git(vararg args:String):Pair<Int,String> {
        val process=ProcessBuilder("git",*args).redirectErrorStream(true).start()
        val output=process.inputStream.bufferedReader().use{it.readText()}.trim()
        return process.waitFor() to output
    }

    // Only the test JVM trusts this fixture CA. No changes to the app or device.
    private fun trustLoopback():File {
        val ca = File(requireNotNull(System.getenv("ASTER_TEST_CA"))).inputStream().use {
            CertificateFactory.getInstance("X.509").generateCertificate(it)
        }
        val store = KeyStore.getInstance("JKS")
        store.load(null)
        store.setCertificateEntry("local-fixture",ca)
        val file=File.createTempFile("aster-local-", ".jks")
        file.outputStream().use { store.store(it,CharArray(0)) }
        System.setProperty("javax.net.ssl.trustStore",file.absolutePath)
        System.setProperty("javax.net.ssl.trustStoreType","JKS")
        return file
    }

    @Test fun scannedInvitationPrefillsButStillRequiresHostConfirmation() {
        val id = UUID.randomUUID()
        val link = "aster://pair?id=$id&code=009811&host=https%3A%2F%2Fexample.org"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
        val controller = Robolectric.buildActivity(MainActivity::class.java, intent).setup()
        app = controller.get()
        try {
            assertEquals(link, field(1).text.toString())
            assertNull(dialog())
            field(2).setText("Scanner")
            click("申请配对")
            assertEquals("https://example.org", dialog()?.findViewById<TextView>(android.R.id.message)?.text?.toString())
            // No enrollment request is made until the explicit confirmation.
            dialog()?.dismiss()
            assertEquals(link, field(1).text.toString())
            val next = link.replace(id.toString(), UUID.randomUUID().toString())
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(next)))
            main.idle()
            assertEquals(next, field(1).text.toString())
            assertNull(dialog())
            controller.newIntent(Intent(Intent.ACTION_VIEW,
                Uri.parse(next.replace("https%3A", "http%3A"))))
            main.idle()
            assertEquals(next, field(1).text.toString())
            assertEquals("扫码邀请无效，请检查链接", app.status.text.toString())
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun invalidInviteOrAttachmentIsRejectedAndRetriesAreStable() {
        val id = java.util.UUID.randomUUID()
        val link = "aster://pair?id=$id&code=009811&host=https%3A%2F%2Fexample.org"
        assertEquals("https://example.org",Invitation(link).origin)
        for(bad in listOf(link+"&code=999999",link+"#fragment",link+"&extra=1",
            link.replace("009811","123"),link.replace("https%3A","http%3A"),
            link.replace("example.org","user%40example.org"))) {
            assertTrue(runCatching { Invitation(bad) }.isFailure)
        }
        val bytes = "task context".toByteArray()
        val transfer = org.json.JSONObject().put("base64",android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP))
        transfer.put("sha256","0".repeat(64))
        assertTrue(runCatching { StagedFile.download("notes.md",transfer) }.isFailure)
        transfer.put("sha256",digest(bytes))
        val file = StagedFile.download("notes.md",transfer)
        val draft = TurnDraft()
        draft.text = "review"
        draft.attach(file)
        draft.attach(file)
        val request = draft.request()
        assertEquals(1,request.files.size)
        assertEquals(request.id,draft.request().id)
        draft.text = "next"
        val next = draft.request()
        assertNotEquals(request.id,next.id)
        draft.accept(request)
        assertEquals("next",draft.text)
        assertEquals(1,draft.files.size)
        draft.accept(next)
        assertTrue(draft.files.isEmpty())
        assertTrue(draft.text.isEmpty())
    }

    @Test fun inboxWaitingFieldFallsBackToKindWhenMissing() {
        assertTrue(noticeWaiting(JSONObject().put("kind","AgentQuestion")))
        assertTrue(noticeWaiting(JSONObject().put("kind","PermissionRequested")))
        assertTrue(noticeWaiting(JSONObject().put("kind","WorkflowQuestion")))
        assertFalse(noticeWaiting(JSONObject().put("kind","TaskCompleted")))
        assertFalse(noticeWaiting(JSONObject().put("kind","AgentQuestion").put("waiting",false)))
        assertTrue(noticeWaiting(JSONObject().put("kind","AgentQuestion").put("waiting",true)))
        assertTrue(noticeWaiting(JSONObject().put("kind","TaskCompleted").put("waiting",true)))
        assertTrue(noticeResolved(JSONObject().put("kind","AgentQuestion").put("waiting",false)))
        assertFalse(noticeResolved(JSONObject().put("kind","AgentQuestion")))
        assertFalse(noticeResolved(JSONObject().put("kind","TaskCompleted").put("waiting",false)))
    }

    @Test fun inboxUsesWaitingAndShowsResolvedNoticesAsHistory() {
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        val title="待办状态 "+UUID.randomUUID().toString().take(8)
        val sid=client.call("create","agent" to "local","title" to title).getJSONObject("data").getString("id")
        var approvalId:String?=null
        try{
            val approval=client.workspace(sid,"create_file",
                "path" to "pending-"+UUID.randomUUID().toString().take(8)+".txt","content" to "x")
                .getJSONObject("data")
            approvalId=approval.getString("id")
            assertEquals("pending",approval.getString("state"))
            val inbox=client.call("inbox").getJSONArray("data")
            val notice=(0 until inbox.length()).map{inbox.getJSONObject(it)}.first{it.getString("session")==sid}
            assertTrue(notice.getBoolean("waiting"))
            app.role=client.call("status").getJSONObject("data").getString("role")
            app.inbox(client)
            click("待办")
            waitFor(title)
            client.call("decide","id" to approvalId,"allow" to false)
            until("resolved notice"){
                val items=client.call("inbox").getJSONArray("data")
                (0 until items.length()).any{items.getJSONObject(it).let{it.getString("session")==sid && !it.getBoolean("waiting")}}
            }
            app.inbox(client)
            waitFor(title)
            waitFor("已解决")
            click("待办")
            main.idle()
            assertFalse(views().filterIsInstance<TextView>().any{it.text.toString()==title})
            click("全部")
            waitFor(title)
        }finally{
            controller.pause().stop().destroy()
            approvalId?.let{id->runCatching{client.call("decide","id" to id,"allow" to false)}}
            runCatching{
                client.call("archive","session" to sid,"archived" to true)
                client.call("delete","session" to sid)
            }
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun decidedTaskShowsResultWithoutApprovalButtons() {
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val client=RemoteHost(app,"https://example.org","token",null,null)
        try{
            app.role="maintainer"
            val details=JSONObject().put("path","README.md").toString()
            for((allow,label) in listOf(true to "已批准",false to "已拒绝")){
                val turn=JSONObject().put("approval","approval-1").put("approval_details",details)
                    .put("decision",allow)
                val parent=app.stack()
                app.page.addView(parent)
                app.taskApproval(client,parent,turn)
                main.idle()
                assertTrue(views().filterIsInstance<TextView>().any{it.text.toString()==label})
                assertTrue(views().filterIsInstance<Button>().none{it.text.toString() in listOf("批准一次","拒绝")})
            }
            val pending=JSONObject().put("approval","approval-2").put("approval_details",details)
            val parent=app.stack()
            app.page.addView(parent)
            app.taskApproval(client,parent,pending)
            main.idle()
            assertTrue(views().filterIsInstance<Button>().any{it.text.toString()=="批准一次"})
            assertTrue(views().filterIsInstance<Button>().any{it.text.toString()=="拒绝"})
            assertNull(taskDecision(JSONObject()))
            assertNull(taskDecision(JSONObject().put("decision",JSONObject.NULL)))
            assertEquals(true,taskDecision(JSONObject().put("decision",true)))
            assertEquals(false,taskDecision(JSONObject().put("decision",false)))
        }finally{
            controller.pause().stop().destroy()
        }
    }

    @Test fun workspaceAccessUsesConfiguredOverrideAndFailsClosedWhenMissing() {
        val broad=JSONObject().put("files",true).put("write_files",true)
            .put("git",true).put("git_write",true).put("terminal",true)
        val narrow=JSONObject().put("files",true).put("write_files",false)
            .put("git",true).put("git_write",false).put("terminal",false)
        val projectList=JSONArray().put(JSONObject().put("id","review").put("title","Review")
            .put("agents",JSONArray().put("local")))
        fun status()=JSONObject().put("agents",JSONArray().put("local"))
            .put("access",JSONObject().put("local",broad))
            .put("projects",projectList)
        val plain=JSONObject().put("agent","local")
        val scoped=JSONObject().put("agent","local").put("project","review")
        assertEquals(broad.toString(),workspaceAccess(status(),plain).toString())
        val old=status()
        assertEquals(broad.toString(),workspaceAccess(old,scoped).toString())
        val invalid=JSONObject().put("agent","local").put("project","missing")
        val removed=JSONObject().put("agent","writer").put("project","review")
        assertEquals(0,workspaceAccess(old,invalid).length())
        assertEquals(0,workspaceAccess(old,removed).length())
        val configured=status().put("configured_projects",JSONArray().put("review"))
            .put("project_access",JSONObject().put("review",narrow))
        val caps=workspaceAccess(configured,scoped)
        assertTrue(caps.getBoolean("files"))
        assertFalse(caps.getBoolean("write_files"))
        assertFalse(caps.getBoolean("git_write"))
        assertFalse(caps.getBoolean("terminal"))
        val unconfigured=status().put("configured_projects",JSONArray())
            .put("project_access",JSONObject().put("review",narrow))
        assertEquals(broad.toString(),workspaceAccess(unconfigured,scoped).toString())
        val missing=status().put("configured_projects",JSONArray().put("review"))
            .put("project_access",JSONObject())
        val closed=workspaceAccess(missing,scoped)
        assertFalse(closed.optBoolean("files",false))
        assertFalse(closed.optBoolean("write_files",false))
        assertFalse(closed.optBoolean("git",false))
        assertFalse(closed.optBoolean("git_write",false))
        assertFalse(closed.optBoolean("terminal",false))
        val managedMissing=status().put("managed_project_access",true)
            .put("project_access",JSONObject())
        assertFalse(workspaceAccess(managedMissing,scoped).optBoolean("files",false))
        val managed=status().put("managed_project_access",true)
            .put("project_access",JSONObject().put("review",narrow))
        assertFalse(workspaceAccess(managed,scoped).optBoolean("write_files",true))
        val overridden=status()
            .put("configured_projects",JSONArray().put("review"))
            .put("project_access",JSONObject().put("review",broad))
        assertEquals(0,workspaceAccess(overridden,invalid).length())
        assertEquals(0,workspaceAccess(overridden,removed).length())
        val managedProjects=status()
            .put("managed_project_access",true)
            .put("project_access",JSONObject().put("review",broad))
        assertEquals(0,workspaceAccess(managedProjects,invalid).length())
        assertEquals(0,workspaceAccess(managedProjects,removed).length())
    }

    @Test fun workspaceAccessFailsClosedWhenModernProtocolOmitsProjects() {
        val broad=JSONObject().put("files",true).put("write_files",true)
            .put("git",true).put("git_write",true).put("terminal",true)
        fun status()=JSONObject().put("agents",JSONArray().put("local"))
            .put("access",JSONObject().put("local",broad))
        val scoped=JSONObject().put("agent","local").put("project","review")
        val modern=listOf(
            JSONObject().put("configured_projects",JSONArray()),
            JSONObject().put("managed_project_access",false),
            JSONObject().put("project_access",JSONObject()),
            JSONObject().put("configured_projects",JSONArray())
                .put("managed_project_access",false).put("project_access",JSONObject()),
        )
        for(fields in modern){
            val missing=status()
            val empty=status().put("projects",JSONArray())
            for(key in fields.keys()){
                missing.put(key,fields.get(key))
                empty.put(key,fields.get(key))
            }
            assertEquals("missing projects $fields",0,workspaceAccess(missing,scoped).length())
            assertEquals("empty projects $fields",0,workspaceAccess(empty,scoped).length())
        }
    }

    @Test fun workspaceAccessKeepsLegacyFallbackWithoutModernFields() {
        val broad=JSONObject().put("files",true).put("write_files",true)
            .put("git",true).put("git_write",true).put("terminal",true)
        fun status()=JSONObject().put("agents",JSONArray().put("local"))
            .put("access",JSONObject().put("local",broad))
        val scoped=JSONObject().put("agent","local").put("project","review")
        assertEquals(broad.toString(),workspaceAccess(status(),scoped).toString())
        assertEquals(broad.toString(),
            workspaceAccess(status().put("projects",JSONArray()),scoped).toString())
        val projectList=JSONArray().put(JSONObject().put("id","review").put("title","Review")
            .put("agents",JSONArray().put("local")))
        val withProjects=status().put("projects",projectList)
        assertEquals(broad.toString(),workspaceAccess(withProjects,scoped).toString())
        assertEquals(0,workspaceAccess(withProjects,
            JSONObject().put("agent","local").put("project","missing")).length())
        assertEquals(0,workspaceAccess(withProjects,
            JSONObject().put("agent","writer").put("project","review")).length())
    }

    @Test fun pendingPushRecognizesOnlyPendingGitPush() {
        fun approval(state:String,details:String)=JSONArray().put(
            JSONObject().put("kind","git").put("state",state).put("details",details))
        val push=JSONObject().put("change",JSONObject().put("operation","push")).toString()
        assertTrue(pendingPush(approval("pending",push)))
        assertFalse(pendingPush(approval("completed",push)))
        val commit=JSONObject().put("change",JSONObject().put("operation","commit")
            .put("message","x")).toString()
        assertFalse(pendingPush(approval("pending",commit)))
        assertFalse(pendingPush(approval("pending","{")))
    }

    @Test fun pendingPushTreatsApprovedGitPushAsInFlight() {
        fun approval(state:String,details:String)=JSONArray().put(
            JSONObject().put("kind","git").put("state",state).put("details",details))
        val push=JSONObject().put("change",JSONObject().put("operation","push")).toString()
        assertTrue(pendingPush(approval("approved",push)))
        val commit=JSONObject().put("change",JSONObject().put("operation","commit")
            .put("message","x")).toString()
        assertFalse(pendingPush(approval("approved",commit)))
        for(state in listOf("completed","rejected","failed","interrupted"))
            assertFalse(state,pendingPush(approval(state,push)))
    }

    @Test fun viewerCanOpenGitPanelWithoutPushOrWriteActions() {
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val viewer=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_VIEWER")),null,null)
        val sid=requireNotNull(System.getenv("ASTER_TEST_SESSION"))
        try{
            val status=viewer.call("status").getJSONObject("data")
            assertEquals("viewer",status.getString("role"))
            val sessions=viewer.call("sessions").getJSONArray("data")
            val session=(0 until sessions.length()).map{sessions.getJSONObject(it)}
                .first{it.getString("id")==sid}
            val access=workspaceAccess(status,session)
            assertTrue(access.optBoolean("files"))
            assertTrue(access.optBoolean("git"))
            assertFalse(access.optBoolean("write_files"))
            assertFalse(access.optBoolean("git_write"))
            assertFalse(access.optBoolean("terminal"))
            app.role="viewer"
            app.workspace(viewer,sid)
            click("Git 与工作树")
            waitFor("状态")
            assertTrue(views().filterIsInstance<Button>().any{it.text.toString()=="状态"})
            assertTrue(views().filterIsInstance<Button>().none{
                it.text.toString() in listOf("申请变更","推送当前分支","推送待审批")
            })
            assertTrue(viewer.workspace(sid,"git_status").getString("data").startsWith("## "))
            val denied=runCatching{viewer.workspace(sid,"git_write","change" to JSONObject().put("operation","push"))}
            assertTrue(denied.isFailure)
            assertEquals("HTTP 403",denied.exceptionOrNull()?.message)
        }finally{
            controller.pause().stop().destroy()
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun gitPanelPushesCurrentBranchThroughExistingApproval() {
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        val sid=requireNotNull(System.getenv("ASTER_TEST_SESSION"))
        val repo=requireNotNull(System.getenv("ASTER_TEST_GIT_REPO"))
        val remote=requireNotNull(System.getenv("ASTER_TEST_GIT_REMOTE"))
        val branch=requireNotNull(System.getenv("ASTER_TEST_GIT_BRANCH"))
        var approvalId:String?=null
        try{
            app.role=client.call("status").getJSONObject("data").getString("role")
            val head=git("-C",repo,"rev-parse","HEAD").second
            assertNotEquals(0,git("--git-dir",remote,"show-ref","--verify","--quiet","refs/heads/$branch").first)
            app.workspace(client,sid)
            click("Git 与工作树")
            click("推送当前分支")
            waitFor("批准一次")
            val approvals=client.call("approvals","session" to sid).getJSONArray("data")
            val pending=(0 until approvals.length()).map{approvals.getJSONObject(it)}
                .first{it.getString("kind")=="git" && it.getString("state")=="pending"}
            approvalId=pending.getString("id")
            val details=JSONObject(pending.getString("details"))
            val change=details.getJSONObject("change")
            assertEquals(1,change.length())
            assertEquals("push",change.getString("operation"))
            assertFalse(change.has("remote"))
            assertFalse(change.has("force"))
            assertFalse(change.has("branch"))
            assertFalse(change.has("path"))
            assertEquals(head,details.getString("head"))
            assertEquals(branch,details.getString("branch"))
            assertEquals("origin",details.getString("remote"))
            assertEquals("refs/heads/$branch",details.getString("upstream_ref"))
            assertTrue(details.getString("push_url_sha256").matches(Regex("[0-9a-f]{64}")))
            assertFalse(details.toString().contains(remote))
            fun pendingPushes():Int {
                val rows=client.call("approvals","session" to sid).getJSONArray("data")
                return (0 until rows.length()).count{row->
                    val item=rows.getJSONObject(row)
                    item.optString("kind")=="git" && item.optString("state")=="pending" &&
                        runCatching{JSONObject(item.getString("details")).getJSONObject("change")
                            .getString("operation")=="push"}.getOrDefault(false)
                }
            }
            assertEquals(1,pendingPushes())
            assertNotEquals(0,git("--git-dir",remote,"show-ref","--verify","--quiet","refs/heads/$branch").first)
            click("工作区")
            waitFor("Git 与工作树")
            click("Git 与工作树")
            until("pending push control"){
                views().filterIsInstance<Button>().any{it.text.toString()=="推送待审批" && !it.isEnabled}
            }
            val pendingButton=views().filterIsInstance<Button>().first{it.text.toString()=="推送待审批"}
            assertFalse(pendingButton.isEnabled)
            assertTrue(views().filterIsInstance<Button>().none{
                it.text.toString()=="推送当前分支" && it.isEnabled
            })
            pendingButton.performClick()
            main.idle()
            assertEquals(1,pendingPushes())
            click("‹")
            waitFor("Git 与工作树")
            click("‹")
            waitFor("批准一次")
            click("批准一次")
            until("remote branch pushed"){
                val (code,out)=git("--git-dir",remote,"rev-parse","--verify","refs/heads/$branch")
                code==0 && out==head
            }
            until("push approval decided"){
                val rows=client.call("approvals","session" to sid).getJSONArray("data")
                (0 until rows.length()).any{rows.getJSONObject(it).let{
                    it.getString("id")==approvalId && it.getString("state")=="completed" &&
                        it.optBoolean("decision")
                }}
            }
            assertEquals(head,git("-C",repo,"rev-parse","HEAD").second)
        }finally{
            controller.pause().stop().destroy()
            approvalId?.let{id->runCatching{client.call("decide","id" to id,"allow" to false)}}
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun projectFilterControlsSessionCreationAndWorkspace() {
        val trust = trustLoopback()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        app = controller.get()
        val origin = "https://localhost:" + requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client = RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        var created: String? = null
        try {
            app.sessions(client)
            click("所有项目")
            val choices = requireNotNull(dialog()?.listView)
            assertEquals("Review project", choices.adapter.getItem(1).toString())
            assertTrue(choices.performItemClick(choices.getChildAt(1),1,1L))
            main.idle()
            waitFor("Review project")
            assertFalse(views().filterIsInstance<TextView>().any { it.text.toString()=="界面验收" })
            click("新建会话")
            field().setText("Scoped Android session")
            click("创建")
            waitFor("Scoped Android session")
            val sessions = client.call("sessions").getJSONArray("data")
            val scoped = (0 until sessions.length()).map{sessions.getJSONObject(it)}
                .first{it.getString("title")=="Scoped Android session"}
            created = scoped.getString("id")
            assertEquals("review",scoped.getString("project"))
            val text = client.call("workspace","session" to scoped.getString("id"),
                "action" to JSONObject().put("op","read").put("path","README.md")).getString("data")
            assertEquals("Project checkout",text)
            val status=client.call("status").getJSONObject("data")
            val configured=status.getJSONArray("configured_projects")
            assertTrue((0 until configured.length()).any{configured.getString(it)=="review"})
            val caps=status.getJSONObject("project_access").getJSONObject("review")
            assertTrue(caps.getBoolean("files"))
            assertFalse(caps.getBoolean("write_files"))
            assertTrue(caps.getBoolean("git"))
            assertFalse(caps.getBoolean("git_write"))
            assertFalse(caps.getBoolean("terminal"))
            val agent=status.getJSONObject("access").getJSONObject("local")
            assertTrue(agent.getBoolean("write_files"))
            assertTrue(agent.getBoolean("git_write"))
            val access=workspaceAccess(status,scoped)
            assertTrue(access.optBoolean("files"))
            assertFalse(access.optBoolean("write_files"))
            assertFalse(access.optBoolean("git_write"))
            app.role=status.getString("role")
            app.workspace(client,scoped.getString("id"))
            waitFor("文件浏览与搜索")
            assertTrue(views().filterIsInstance<Button>().any{it.text.toString()=="Git 与工作树"})
            assertTrue(views().filterIsInstance<Button>().none{it.text.toString()=="终端"})
            click("Git 与工作树")
            waitFor("状态")
            assertTrue(views().filterIsInstance<Button>().none{
                it.text.toString() in listOf("申请变更","推送当前分支","推送待审批")
            })
            click("‹")
            waitFor("文件浏览与搜索")
            click("文件浏览与搜索")
            waitFor("README.md")
            click("README.md")
            waitFor("Project checkout")
            assertTrue(views().filterIsInstance<Button>().none{
                it.text.toString() in listOf("编辑文件","申请删除")
            })
        } finally {
            controller.pause().stop().destroy()
            created?.let {
                client.call("archive","session" to it,"archived" to true)
                client.call("delete","session" to it)
            }
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun staleProjectAndRemovedAgentWorkspaceFailsClosed() {
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        val cases=listOf(
            "invalid project" to requireNotNull(System.getenv("ASTER_TEST_STALE_PROJECT")),
            "removed agent" to requireNotNull(System.getenv("ASTER_TEST_STALE_AGENT")),
        )
        try{
            val status=client.call("status").getJSONObject("data")
            assertTrue(status.getJSONArray("projects").length()>0)
            val sessions=client.call("sessions").getJSONArray("data")
            val rows=(0 until sessions.length()).map{sessions.getJSONObject(it)}
            for((name,id) in cases){
                val session=rows.first{it.getString("id")==id}
                val access=workspaceAccess(status,session)
                for(cap in listOf("files","write_files","git","git_write","terminal"))
                    assertFalse("$name $cap",access.optBoolean(cap,false))
                val denied=runCatching{client.workspace(id,"read","path" to "README.md")}
                assertTrue("$name denied",denied.isFailure)
                assertEquals("$name protocol","HTTP 400",denied.exceptionOrNull()?.message)
                app.role=status.getString("role")
                app.workspace(client,id)
                waitFor("此 Agent 没有已开启的工作区工具。")
                assertTrue("$name tools",views().filterIsInstance<Button>().none{
                    it.text.toString() in listOf("文件浏览与搜索","Git 与工作树","终端")
                })
            }
        }finally{
            controller.pause().stop().destroy()
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test
    @Config(qualifiers="w320dp-h600dp-night-mdpi")
    fun compactDarkLayoutKeepsControlsVisible() {
        val trust = trustLoopback()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        app = controller.get()
        try {
            assertTrue(app.colors.night)
            val origin = "https://localhost:" + requireNotNull(System.getenv("ASTER_TEST_PORT"))
            val client = RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
            val sid = requireNotNull(System.getenv("ASTER_TEST_SESSION"))
            app.role = client.call("status").getJSONObject("data").getString("role")
            app.thread(client,sid,"Aster")
            field().setText("Review")
            val send = action("发送")
            val pos = IntArray(2)
            send.getLocationOnScreen(pos)
            assertTrue("Composer action clipped horizontally",pos[0]>=0 && pos[0]+send.width<=app.window.decorView.width)
            assertTrue("Composer action clipped vertically",pos[1]+send.height<=app.window.decorView.height)
            assertTrue(app.scroll.height>app.window.decorView.height/3)
        } finally {
            controller.pause().stop().destroy()
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test
    @Config(qualifiers="w320dp-h600dp-night-mdpi")
    fun agentDirectoryRespectsRolesAndNeverReplaysAStaleConfirmation() {
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        fun host(key:String) = RemoteHost(app,origin,requireNotNull(System.getenv(key)),null,null)
        val client=host("ASTER_TEST_TOKEN")
        val reader=host("ASTER_TEST_VIEWER")
        fun profile()=agentProfiles(client.call("status").getJSONObject("data")).first { it.name=="local" }
        fun state()=requireNotNull(profile().state)
        fun choose(title:String){
            val menu=requireNotNull(dialog()).listView
            val index=(0 until menu.count).first{menu.adapter.getItem(it)==title}
            menu.performItemClick(menu.getChildAt(index),index,index.toLong())
            main.idle()
        }
        try {
            val initial=profile()
            app.agentDirectory(reader)
            waitFor("local")
            assertTrue(views().none {it is Button && it.text.toString() in listOf("管理","暂停调度","新建会话")})
            assertTrue(runCatching{reader.controlAgent(initial,"drain")}.isFailure)
            assertEquals(initial.state,state())
            app.sessions(client)
            click("Agent 管理")
            waitFor("local")
            field().setText("local")
            assertFalse(views().any{it is TextView && it.text.toString()=="structured"})
            val control=action("管理")
            val position=IntArray(2)
            control.getLocationOnScreen(position)
            assertTrue(position[0]>=0 && position[0]+control.width<=app.window.decorView.width)
            click("暂停调度")
            waitFor("恢复调度")
            assertFalse(state().enabled)
            assertTrue(runCatching{client.controlAgent(initial,"resume")}.isFailure)
            click("管理")
            choose("并发上限")
            choose("1 个任务")
            until("agent capacity"){state().concurrency==1}
            waitFor("0 / 1")
            click("管理")
            choose("重启 Agent")
            // An independent connection changes the setting while the alert is open.
            client.controlAgent(profile(),"limit")
            click("确认重启")
            waitFor("任务或设置已变化，请核对后重试")
            waitFor("0 / 2")
            assertFalse(state().enabled)
            click("恢复调度")
            waitFor("暂停调度")
            assertTrue(state().enabled)
            click("管理")
            choose("停止 Agent")
            click("确认停止")
            waitFor("恢复调度")
            click("管理")
            choose("重启 Agent")
            click("确认重启")
            waitFor("暂停调度")
            assertTrue(state().enabled)
            assertEquals(initial.state!!.revision+6,state().revision)
            val legacy=agentProfiles(JSONObject().put("agents",JSONArray().put("older")))
            assertNull(legacy.single().state)
        } finally {
            controller.pause().stop().destroy()
            runCatching{if(!state().enabled)client.controlAgent(profile(),"resume")}
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun inFlightInstructionRetainsUnsentTextAndUsesOnlyOneTurn(){
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        val sid=client.call("create","agent" to "steering","title" to "补充验收").getJSONObject("data").getString("id")
        try {
            app.role=client.call("status").getJSONObject("data").getString("role")
            app.thread(client,sid,"补充验收")
            field().setText("one")
            click("发送")
            waitFor("补充本轮")
            waitFor("排队")
            val input=field()
            input.setText("Review tests")
            val draft=requireNotNull(client.drafts[sid])
            val task=client.call("history","session" to sid).getJSONArray("data").getJSONObject(0)
            val request=draft.request(task.getString("id"))
            assertEquals(request.id,draft.request(task.getString("id")).id)
            // Type the next draft in the same UI tick, before the HTTP response.
            assertTrue(action("补充本轮").performClick())
            input.setText("unfinished follow up")
            waitFor("本轮补充  ·  已送达")
            waitFor("已完成")
            assertEquals("unfinished follow up",field().text.toString())
            request.send(client,sid)
            val result=client.call("history","session" to sid).getJSONArray("data")
            assertEquals(1,result.length())
            val receipts=result.getJSONObject(0).getJSONArray("steering")
            assertEquals(1,receipts.length())
            assertEquals("Review tests",receipts.getJSONObject(0).getString("text"))
            assertEquals("injected",receipts.getJSONObject(0).getString("state"))
            assertFalse(views().any{it is Button && it.text.toString()=="补充本轮"})
        }finally{
            controller.pause().stop().destroy()
            runCatching {client.call("archive","session" to sid,"archived" to true)}
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun nativeQuestionKeepsUnsentInputAndClosesOnAnotherDeviceAnswer(){
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val token=requireNotNull(System.getenv("ASTER_TEST_TOKEN"))
        val client=RemoteHost(app,origin,token,null,null)
        val other=RemoteHost(app,origin,token,null,null)
        fun start(prompt:String):String{
            val sid=client.call("create","agent" to "writer","title" to "交互检查").getJSONObject("data").getString("id")
            client.call("submit","id" to UUID.randomUUID().toString(),"session" to sid,"prompt" to prompt)
            app.thread(client,sid,"交互检查")
            if(prompt=="mobile"){
                waitFor("计划  1 / 4    ·    工具  3")
                waitFor("确认本次改动范围")
                field().setText("draft after answer")
                click("展开")
                waitFor("工具记录")
                waitFor("执行命令")
                controller.pause().stop()
                other.call("rename","session" to sid,"title" to "更新范围")
                controller.start().resume()
                waitFor("收起")
                waitFor("更新示例与文档")
                assertEquals("draft after answer",field().text.toString())
                click("收起")
            }
            click("查看问题")
            waitFor("发送回答")
            return sid
        }
        try{
            app.role=client.call("status").getJSONObject("data").getString("role")
            val accepted=start("mobile")
            assertFalse(views().filterIsInstance<Button>().first{it.text.toString()=="发送回答"}.isEnabled)
            click("文档和代码")
            field().setText("notes")
            app.onBackPressed()
            click("查看问题")
            waitFor("✓   文档和代码")
            assertEquals("notes",field().text.toString())
            click("发送回答")
            waitFor("已完成")
            assertTrue(client.questionDrafts.isEmpty())
            waitFor("计划  4 / 4    ·    工具  3")
            assertEquals("draft after answer",field().text.toString())
            click("展开")
            waitFor("运行回归测试")
            val task=client.call("history","session" to accepted).getJSONArray("data").getJSONObject(0)
            assertEquals("answer verified",task.getString("output"))
            assertEquals("accepted",task.getJSONArray("questions").getJSONObject(0).getString("state"))
            client.call("archive","session" to accepted,"archived" to true)

            val dismissed=start("cancel")
            field().setText("unsent")
            controller.pause().stop()
            val draft=client.questionDrafts.values.single()
            other.call("answer_question","session" to dismissed,"task" to draft.task,
                "id" to draft.id,"action" to "cancel")
            controller.start().resume()
            waitFor("已取消提问  ·  这次交付需要哪些内容？")
            waitFor("已完成")
            assertTrue(client.questionDrafts.isEmpty())
            client.call("archive","session" to dismissed,"archived" to true)
        }finally{
            controller.pause().stop().destroy()
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun pinnedSessionsAndReviewLinksUseServerState(){
        val trust=trustLoopback()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        app=controller.get()
        val origin="https://localhost:"+requireNotNull(System.getenv("ASTER_TEST_PORT"))
        val client=RemoteHost(app,origin,requireNotNull(System.getenv("ASTER_TEST_TOKEN")),null,null)
        val sid=client.call("create","agent" to "structured","title" to "图表验收").getJSONObject("data").getString("id")
        fun cards()=client.call("board").getJSONArray("data")
        try {
            app.sessions(client)
            waitFor("图表验收")
            click("更多")
            val menu=requireNotNull(dialog()).listView
            assertEquals("置顶会话",menu.adapter.getItem(0))
            menu.performItemClick(menu.getChildAt(0),0,0)
            until("pinned on server"){
                val card=cards().getJSONObject(0)
                card.getJSONObject("session").getString("id")==sid && card.getBoolean("pinned")
            }
            waitFor("图表验收")
            val flow=UUID.randomUUID().toString()
            val question=JSONObject().put("key","scope").put("step",JSONObject().put("type","question").put("question","需要核对哪些内容？"))
            client.operation("workflow","save","workflow" to JSONObject().put("id",flow).put("name","确认范围").put("nodes",JSONArray().put(question)))
            controller.pause().stop()
            val run=client.operation("workflow","start","id" to flow,"input" to "","session" to sid,
                "request_id" to UUID.randomUUID().toString()).getJSONObject("data").getString("id")
            until("question available while stopped"){cards().getJSONObject(0).optString("question_run")==run}
            controller.restart().start().resume()
            waitFor("查看提问")
            field().setText("图表")
            click("待处理")
            click("查看提问")
            waitFor("需要核对哪些内容？")
            field().setText("scope")
            click("提交回答")
            until("answer reached server"){
                client.operation("workflow","inspect","run" to run).getJSONObject("data")
                    .getJSONObject("run").getString("output")=="scope"
            }
            fun save(id:Any,version:Int,body:String) = client.operation("artifact","save","id" to id,
                "expected" to version,"session" to sid,"title" to "版本检查","format" to "text","content" to body)
                    .getJSONObject("data").getJSONObject("artifact").getString("id")
            val doc=save(JSONObject.NULL,0,"初版内容")
            save(doc,1,"修订版")
            client.operation("artifact","comment","id" to doc,"version" to 1,"anchor" to "L1","body" to "保留初版")
            app.inbox(client)
            click("标为已读")
            until("single read"){client.call("inbox").getJSONArray("data").getJSONObject(0).getBoolean("seen")}
            click("查看评论")
            waitFor("初版内容")
            click("标为已解决")
            until("resolved version one"){
                client.operation("artifact","read","id" to doc,"version" to 1).getJSONObject("data").getJSONArray("comments").getJSONObject(0).getBoolean("resolved")
            }
            client.call("submit","id" to UUID.randomUUID().toString(),"session" to sid,"prompt" to "first")
            until("number of reported turns"){
                client.call("usage_report","session" to sid,"days" to 7).getJSONObject("data").getJSONArray("rows").length()==1
            }
            app.usage(client)
            waitFor("每日用量")
            click("前一天")
            waitFor("当天没有上报记录")
            click("累计")
            waitFor("USD 0.0100")
        } finally {
            controller.pause().stop().destroy()
            runCatching{
                client.call("archive","session" to sid,"archived" to true)
                client.call("delete","session" to sid)
            }
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }

    @Test fun authenticateComposeApproveAndReopenPty() {
        val trust = trustLoopback()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        app = controller.get()
        try {
            click("邀请配对")
            waitFor("申请配对")
            click("令牌登录")
            val address = "https://localhost:" + requireNotNull(System.getenv("ASTER_TEST_PORT"))
            val credential = requireNotNull(System.getenv("ASTER_TEST_TOKEN"))
            val sid = requireNotNull(System.getenv("ASTER_TEST_SESSION"))
            val client = RemoteHost(app,address,credential,null,null)
            field().setText(address)
            field(1).setText(credential)
            click("连接工作区")
            click("打开会话")
            click("记忆库")
            waitFor("写作约定")
            click("引用此版本")
            waitFor("取消引用")
            click("完成")
            field().setText("Review")
            val send = action("发送")
            val point = IntArray(2)
            send.getLocationOnScreen(point)
            val height = app.window.decorView.height
            assertTrue("No message viewport: height=$height, send top=" + point[1],
                height > 0 && point[1] > height * 0.68 && point[1] + send.height <= height)
            assertTrue(app.scroll.height > height / 3)
            click("发送")
            waitFor("已完成")
            click("工作区")
            click("文件浏览与搜索")
            click("README.md")
            click("编辑文件")
            assertEquals("Draft",field().text.toString())
            field().append("Ready")
            click("提交修改审批")
            waitFor("批准一次")
            fun read() = client.workspace(sid,"read","path" to "README.md").getString("data")
            assertEquals("Draft",read())
            click("批准一次")
            until("applied change") { read()=="DraftReady" }
            click("工作区")
            click("终端")
            click("新建终端")
            waitFor("Ctrl+C")
            field().setText("pwd")
            click("发送")
            click("尺寸")
            val sizes = requireNotNull(dialog()).listView
            sizes.performItemClick(sizes.getChildAt(0),0,0)
            until("resized PTY") {
                views().filterIsInstance<TextView>().any { it.text.startsWith("40 × 18") }
            }
            val id = client.workspace(sid,"terminals").getJSONArray("data").getString(0)
            until("PTY output") {
                val screen = client.workspace(sid,"terminal_screen","id" to id).getJSONObject("data")
                screen.getInt("rows")==18 && screen.getInt("cols")==40 && screen.getJSONArray("lines").toString().contains("pwd")
            }
            @Suppress("DEPRECATION")
            app.onBackPressed()
            click("连接  ·  "+id.take(8))
            click("关闭")
            requireNotNull(dialog()).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            waitFor("新建终端")
            until("closed PTY") { client.workspace(sid,"terminals").getJSONArray("data").length()==0 }
        } finally {
            controller.pause().stop().destroy()
            trust.delete()
            System.clearProperty("javax.net.ssl.trustStore")
            System.clearProperty("javax.net.ssl.trustStoreType")
        }
    }
}
