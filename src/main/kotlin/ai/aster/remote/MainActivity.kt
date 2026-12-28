package ai.aster.remote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.KeyChain
import android.text.InputType
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private var host: RemoteHost? = null
    private var alias: String? = null
    private var ca: Uri? = null
    private lateinit var chooseCa: Button
    private var generation = 0
    private var selected: String? = null
    private var inForeground = false
    private var cursor = 0L

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            val inset = (16 * resources.displayMetrics.density).toInt()
            setPadding(inset, inset, inset, inset)
        }
        status = TextView(this).apply { textSize = 16f }
        root.addView(status)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(page) })
        setContentView(root)
        connection()
    }

    private fun label(parent: LinearLayout, value: String, size: Float = 16f) {
        parent.addView(TextView(this).apply {
            text = value
            textSize = size
            setTextIsSelectable(true)
            setPadding(0, 12, 0, 12)
        })
    }

    private fun button(parent: LinearLayout, title: String, action: () -> Unit): Button {
        val view = Button(this).apply {
            text = title
            isAllCaps = false
            setOnClickListener { action() }
        }
        parent.addView(view)
        return view
    }

    private fun field(hintText: String) = EditText(this).apply {
        hint = hintText
        isSaveEnabled = false
        page.addView(this)
    }

    private fun <T> load(job: () -> T, success: (T) -> Unit) {
        val version = generation
        worker.execute {
            val result = runCatching(job)
            runOnUiThread {
                if (version == generation && !isDestroyed) {
                    result.onSuccess {
                        status.text = "Aster"
                        success(it)
                    }.onFailure { status.text = it.message ?: "Connection failed" }
                }
            }
        }
    }

    private fun connection() {
        generation++
        selected = null
        alias = null
        ca = null
        host = null
        page.removeAllViews()
        status.text = "Aster"
        label(page, "Connect to Server", 24f)
        val address = field("HTTPS server or relay URL")
        val token = field("Server token").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        chooseCa = button(page, "Select relay connection's server CA") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "*/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }, 1)
        }
        val certificate = TextView(this)
        page.addView(certificate)
        button(page, "Choose device certificate") {
            KeyChain.choosePrivateKeyAlias(this, { name ->
                runOnUiThread { alias = name; certificate.text = name ?: "" }
            }, null, null, null as String?, -1, alias)
        }
        button(page, "Connect") {
            val origin = address.text.toString().trim()
            val bearer = token.text.toString().trim()
            val identity = alias
            val root = ca
            load({
                val client = RemoteHost(applicationContext, origin, bearer, identity, root)
                client.call("status")
                client
            }) { client -> host = client; sessions(client) }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) {
            ca = data?.data
            chooseCa.text = "Change server CA"
        }
    }

    private fun sessions(client: RemoteHost) {
        generation++
        selected = null
        page.removeAllViews()
        button(page, "Disconnect") { connection() }
        button(page, "Refresh sessions") { sessions(client) }
        load({
            val agents = client.call("status").getJSONObject("data").getJSONArray("agents")
            val sessions = client.call("sessions").getJSONArray("data")
            agents to sessions
        }) { (agents, sessions) ->
            val selector = Spinner(this)
            selector.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
                List(agents.length()) { agents.getString(it) })
            page.addView(selector)
            val title = field("Session title")
            button(page, "New session") {
                val agent = selector.selectedItem?.toString() ?: return@button
                val name = title.text.toString().trim()
                if (name.isNotEmpty()) load({
                    client.call("create", "agent" to agent, "title" to name).getJSONObject("data")
                }) { thread(client, it.getString("id")) }
            }
            for (i in 0 until sessions.length()) {
                val session = sessions.getJSONObject(i)
                if (!session.getBoolean("archived")) {
                    button(page, session.getString("title")) { thread(client, session.getString("id")) }
                }
            }
        }
    }

    private fun thread(client: RemoteHost, id: String) {
        generation++
        selected = id
        cursor = 0
        page.removeAllViews()
        button(page, "Sessions") { sessions(client) }
        val turns = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(turns)
        val draft = field("Message")
        var pending: Pair<String, String>? = null
        button(page, "Send") {
            val prompt = draft.text.toString()
            if (prompt.isBlank()) return@button
            val request = pending?.takeIf { it.first == prompt } ?: (prompt to UUID.randomUUID().toString())
            pending = request
            load({ client.call("submit", "session" to id, "prompt" to prompt, "id" to request.second) }) {
                if (pending == request && draft.text.toString() == prompt) draft.text.clear()
                pending = null
            }
        }
        val version = generation
        var first = true
        fun poll() {
            if (generation != version || !inForeground) return
            val after = cursor
            load({
                runCatching {
                    val events = client.call("events", "after" to after, "session" to id, "wait_ms" to 700)
                        .getJSONArray("data")
                    val next = if (events.length() == 0) after else events.getJSONObject(events.length()-1).getLong("seq")
                    val items = if (first || next > after) client.call("history", "session" to id).getJSONArray("data") else null
                    next to items
                }
            }) { result ->
                result.onSuccess { (next, items) ->
                    if (items != null) render(client, turns, items)
                    cursor = next
                    first = false
                }.onFailure { status.text = it.message ?: "Offline" }
                page.postDelayed({ poll() }, if (result.isSuccess) 100L else 2500L)
            }
        }
        poll()
    }

    private fun render(client: RemoteHost, turns: LinearLayout, items: JSONArray) {
        turns.removeAllViews()
        for (i in 0 until items.length()) {
            val task: JSONObject = items.getJSONObject(i)
            label(turns, task.getString("prompt"), 19f)
            label(turns, task.getString("state"), 14f)
            label(turns, task.getString("output"))
            if (!task.isNull("error")) label(turns, task.getString("error"))
            if (task.getString("state") in listOf("queued", "running")) {
                button(turns, "Stop") { load({ client.call("cancel", "id" to task.getString("id")) }) {} }
            }
            if (!task.isNull("approval") && !task.isNull("approval_details")) {
                label(turns, task.getString("approval_details"))
                for (allow in listOf(false, true)) {
                    button(turns, if (allow) "Allow once" else "Deny") {
                        load({ client.call("decide", "id" to task.getString("approval"), "allow" to allow) }) {}
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        inForeground = true
        val client = host ?: return
        selected?.let { thread(client, it) } ?: sessions(client)
    }

    override fun onStop() {
        inForeground = false
        generation++
        super.onStop()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
