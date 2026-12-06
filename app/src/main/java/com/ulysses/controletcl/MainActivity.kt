package com.ulysses.controletcl

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.text.InputType
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.util.concurrent.Executors
import javax.net.ssl.SSLException

class MainActivity : Activity(), RemoteClient.Listener {

    private val io = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences
    private var certStore: CertStore? = null
    private var remote: RemoteClient? = null
    private var pickerOpen = false

    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var shortcutsBox: LinearLayout
    private lateinit var textInput: EditText

    companion object {
        private val BG = 0xFF0E0F13.toInt()
        private val PANEL = 0xFF1B1E26.toInt()
        private val BTN = 0xFF272B36.toInt()
        private val ACCENT = 0xFF3D7BFF.toInt()
        private val RED = 0xFFD93636.toInt()
        private val GREEN = 0xFF2ECC71.toInt()
        private val MUTED = 0xFF9AA0AE.toInt()
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

        private val DEFAULT_SHORTCUTS = listOf(
            "YouTube|com.google.android.youtube.tv",
            "Netflix|com.netflix.ninja",
            "Globoplay|com.globo.globotv",
            "Prime Video|com.amazon.amazonvideo.livingroom",
            "Disney+|com.disney.disneyplus",
            "Max|com.wbd.stream",
            "Spotify|com.spotify.tv.android"
        )
    }

    // ---------------- ciclo de vida ----------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("app", Context.MODE_PRIVATE)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        setContentView(buildUi())
        renderShortcuts()
    }

    override fun onStart() {
        super.onStart()
        connect()
    }

    override fun onStop() {
        super.onStop()
        remote?.close()
        remote = null
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdown()
    }

    @Synchronized
    private fun certs(): CertStore {
        certStore?.let { return it }
        val c = CertStore(applicationContext)
        certStore = c
        return c
    }

    // ---------------- conexão ----------------

    private fun tvName(): String = prefs.getString("tvName", null) ?: "TV"

    private fun connect() {
        val host = prefs.getString("host", null)
        if (host == null) {
            setStatus("Toque em TV para escolher sua TV", false)
            showTvPicker()
            return
        }
        if (!prefs.getBoolean("paired_$host", false)) {
            startPairing(host)
            return
        }
        if (remote != null) return
        setStatus("Conectando à ${tvName()}…", false)
        val r = RemoteClient({ certs() }, host, this)
        remote = r
        r.start()
    }

    override fun onReady(client: RemoteClient) {
        ui.post {
            if (client !== remote) return@post
            setStatus("Conectado · ${tvName()}", true)
        }
    }

    override fun onVolume(client: RemoteClient, level: Int, max: Int, muted: Boolean) {
        ui.post {
            if (client !== remote) return@post
            val vol = if (muted) "mudo" else "volume $level"
            setStatus("Conectado · ${tvName()} · $vol", true)
        }
    }

    override fun onClosed(client: RemoteClient, error: Exception?, wasReady: Boolean) {
        ui.post {
            if (client !== remote) return@post
            remote = null
            val refused = error is SSLException || error is EOFException ||
                (error is SocketException && error !is ConnectException && error !is NoRouteToHostException)
            when {
                wasReady -> setStatus("Conexão caiu. Toque num botão para reconectar.", false)
                refused -> {
                    setStatus("A TV não reconheceu este celular", false)
                    prefs.edit().remove("paired_${client.host}").apply()
                    AlertDialog.Builder(this)
                        .setTitle("Parear de novo?")
                        .setMessage("A TV não reconheceu este celular. Vamos parear: vai aparecer um código na tela da TV.")
                        .setPositiveButton("Parear") { _, _ -> startPairing(client.host) }
                        .setNegativeButton("Agora não", null)
                        .show()
                }
                else -> setStatus("Não achei a TV (${client.host}). Ela está ligada e no mesmo Wi-Fi?", false)
            }
        }
    }

    private fun send(action: (RemoteClient) -> Unit) {
        val r = remote
        if (r == null || !r.ready) {
            if (r == null) connect()
            toast("Conectando à TV…")
            return
        }
        io.execute {
            try { action(r) } catch (_: Exception) { /* a leitura percebe a queda */ }
        }
    }

    private fun sendKey(code: Int) = send { it.key(code) }

    // ---------------- pareamento ----------------

    private fun startPairing(host: String) {
        setStatus("Pareando… olhe para a TV", false)
        io.execute {
            val session = try { PairingSession(certs(), host) } catch (e: Exception) {
                ui.post { alert("Erro ao preparar o pareamento: ${e.message}") }
                return@execute
            }
            try {
                session.start()
                ui.post { askCode(session, host) }
            } catch (e: Exception) {
                session.close()
                ui.post {
                    setStatus("Não consegui parear", false)
                    alert("Não consegui falar com a TV em $host.\n\nConfira se a TV está ligada e no mesmo Wi-Fi do celular.\n\n(${e.message})")
                }
            }
        }
    }

    private fun askCode(session: PairingSession, host: String) {
        val input = EditText(this).apply {
            hint = "Ex.: A1B2C3"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.LengthFilter(6), InputFilter.AllCaps())
            textSize = 28f
            gravity = Gravity.CENTER
            typeface = Typeface.MONOSPACE
        }
        AlertDialog.Builder(this)
            .setTitle("Código da TV")
            .setMessage("Digite o código de 6 caracteres que apareceu na tela da TV.")
            .setView(padded(input))
            .setCancelable(false)
            .setPositiveButton("Parear") { _, _ ->
                val code = input.text.toString()
                io.execute {
                    try {
                        session.finish(code)
                        session.close()
                        prefs.edit().putBoolean("paired_$host", true).apply()
                        ui.post { toast("Pareado!"); connect() }
                    } catch (e: WrongCodeException) {
                        session.close()
                        ui.post {
                            AlertDialog.Builder(this)
                                .setTitle("Código errado")
                                .setMessage("Vamos tentar de novo — vai aparecer um código novo na TV.")
                                .setPositiveButton("Tentar de novo") { _, _ -> startPairing(host) }
                                .setNegativeButton("Cancelar", null)
                                .show()
                        }
                    } catch (e: Exception) {
                        session.close()
                        ui.post { alert("O pareamento falhou: ${e.message}") }
                    }
                }
            }
            .setNegativeButton("Cancelar") { _, _ ->
                io.execute { session.close() }
                setStatus("Pareamento cancelado", false)
            }
            .show()
        input.requestFocus()
    }

    // ---------------- escolher TV ----------------

    private fun showTvPicker() {
        if (pickerOpen) return
        pickerOpen = true
        val labels = ArrayList<String>()
        val names = ArrayList<String>()
        val hosts = ArrayList<String>()
        labels.add("Digitar o IP da TV…"); names.add(""); hosts.add("")
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        val discovery = TvDiscovery(this) { name, host ->
            ui.post {
                if (!hosts.contains(host)) {
                    labels.add(0, "$name  ($host)"); names.add(0, name); hosts.add(0, host)
                    adapter.notifyDataSetChanged()
                }
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Procurando TVs no Wi-Fi…")
            .setAdapter(adapter) { _, which ->
                if (hosts[which].isEmpty()) askIp() else chooseTv(names[which], hosts[which])
            }
            .setNegativeButton("Fechar", null)
            .create()
        dialog.setOnDismissListener {
            discovery.stop()
            pickerOpen = false
        }
        discovery.start()
        dialog.show()
    }

    private fun askIp() {
        val input = EditText(this).apply {
            hint = "Ex.: 192.168.0.15"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.getString("host", ""))
        }
        AlertDialog.Builder(this)
            .setTitle("IP da TV")
            .setMessage("Na TV: Configurações → Rede e Internet → sua rede Wi-Fi. Lá aparece o endereço IP.")
            .setView(padded(input))
            .setPositiveButton("OK") { _, _ ->
                val ip = input.text.toString().trim()
                if (ip.isNotEmpty()) chooseTv("TV", ip)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun chooseTv(name: String, host: String) {
        prefs.edit().putString("host", host).putString("tvName", name.ifBlank { "TV" }).apply()
        remote?.close()
        remote = null
        connect()
    }

    // ---------------- atalhos ----------------

    private fun loadShortcuts(): MutableList<Pair<String, String>> {
        val raw = prefs.getString("shortcuts", null)?.split("\n") ?: DEFAULT_SHORTCUTS
        return raw.mapNotNull {
            val p = it.split("|", limit = 2)
            if (p.size == 2 && p[0].isNotBlank()) p[0] to p[1] else null
        }.toMutableList()
    }

    private fun saveShortcuts(list: List<Pair<String, String>>) {
        prefs.edit().putString("shortcuts", list.joinToString("\n") { "${it.first}|${it.second}" }).apply()
    }

    private fun launchApp(target: String) {
        val link = if (target.contains("://")) target else "market://launch?id=$target"
        send { it.launch(link) }
    }

    private fun renderShortcuts() {
        shortcutsBox.removeAllViews()
        val list = loadShortcuts()
        list.chunked(3).forEachIndexed { idx, chunk ->
            val views = ArrayList<View>()
            for ((name, target) in chunk) {
                val b = button(name, PANEL, 15f) { launchApp(target) }
                b.setOnLongClickListener {
                    confirmRemove(name, target)
                    true
                }
                views.add(b)
            }
            while (views.size < 3) views.add(View(this))
            shortcutsBox.addView(row(54, *views.toTypedArray()), LinearLayout.LayoutParams(MATCH, WRAP).apply {
                if (idx > 0) topMargin = dp(10)
            })
        }
    }

    private fun confirmRemove(name: String, target: String) {
        AlertDialog.Builder(this)
            .setTitle("Apagar atalho?")
            .setMessage("Tirar \"$name\" dos atalhos?")
            .setPositiveButton("Apagar") { _, _ ->
                val list = loadShortcuts()
                list.remove(name to target)
                saveShortcuts(list)
                renderShortcuts()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addShortcut() {
        val nameInput = EditText(this).apply { hint = "Nome (ex.: Telecine)" }
        val targetInput = EditText(this).apply {
            hint = "Pacote do app (ex.: com.netflix.ninja)"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(nameInput)
            addView(targetInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Novo atalho")
            .setMessage("O pacote aparece no endereço do app na Play Store (o que vem depois de \"id=\"). Também aceita um link.")
            .setView(box)
            .setPositiveButton("Salvar") { _, _ ->
                val n = nameInput.text.toString().trim().replace("|", " ")
                val t = targetInput.text.toString().trim()
                if (n.isNotEmpty() && t.isNotEmpty()) {
                    val list = loadShortcuts()
                    list.add(n to t)
                    saveShortcuts(list)
                    renderShortcuts()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------- entradas ----------------

    private fun showInputs() {
        val options = arrayOf("HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "TV (antena)", "Painel de entradas da TV")
        val codes = intArrayOf(Keys.HDMI1, Keys.HDMI2, Keys.HDMI3, Keys.HDMI4, Keys.TV, Keys.TV_INPUT)
        AlertDialog.Builder(this)
            .setTitle("Entrada (source)")
            .setItems(options) { _, which -> sendKey(codes[which]) }
            .setNegativeButton("Fechar", null)
            .show()
    }

    // ---------------- texto ----------------

    private fun sendText() {
        val t = textInput.text.toString()
        if (t.isEmpty()) return
        send { it.text(t) }
        textInput.setText("")
    }

    // ---------------- tela ----------------

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }

        // cabeçalho
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(this).apply {
            text = "Controle TCL"
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        })
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(MUTED) }
        }
        statusRow.addView(statusDot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { rightMargin = dp(6) })
        statusText = TextView(this).apply {
            setTextColor(MUTED)
            textSize = 13f
            text = "Desconectado"
        }
        statusRow.addView(statusText)
        titles.addView(statusRow)
        header.addView(titles, LinearLayout.LayoutParams(0, WRAP, 1f))
        header.addView(button("TV", PANEL, 15f) { showTvPicker() }, LinearLayout.LayoutParams(dp(72), dp(44)))
        root.addView(header)

        // liga, entrada, configurações
        addRow(root, row(52,
            keyButton("⏻", Keys.POWER, RED, 22f),
            button("Entrada", BTN, 15f) { showInputs() },
            keyButton("⚙", Keys.SETTINGS, size = 22f)
        ), 18)

        // direcional
        addRow(root, row(70, View(this), keyButton("▲", Keys.UP, repeat = true), View(this)), 18)
        addRow(root, row(70,
            keyButton("◀", Keys.LEFT, repeat = true),
            keyButton("OK", Keys.CENTER, ACCENT, 20f),
            keyButton("▶", Keys.RIGHT, repeat = true)
        ))
        addRow(root, row(70, View(this), keyButton("▼", Keys.DOWN, repeat = true), View(this)))

        addRow(root, row(52,
            keyButton("↩ Voltar", Keys.BACK, size = 15f),
            keyButton("⌂ Início", Keys.HOME, size = 15f),
            keyButton("☰ Menu", Keys.MENU, size = 15f)
        ), 14)

        // volume e canais
        root.addView(section("Volume e canais"))
        addRow(root, row(56,
            keyButton("Vol −", Keys.VOL_DOWN, size = 16f, repeat = true),
            keyButton("🔇", Keys.MUTE),
            keyButton("Vol +", Keys.VOL_UP, size = 16f, repeat = true)
        ), 8)
        addRow(root, row(56,
            keyButton("Canal −", Keys.CH_DOWN, size = 16f, repeat = true),
            keyButton("Info", Keys.INFO, size = 15f),
            keyButton("Canal +", Keys.CH_UP, size = 16f, repeat = true)
        ))
        addRow(root, row(52,
            keyButton("⏮", Keys.PREV),
            keyButton("⏪", Keys.REWIND, repeat = true),
            keyButton("⏯", Keys.PLAY_PAUSE),
            keyButton("⏩", Keys.FORWARD, repeat = true),
            keyButton("⏭", Keys.NEXT)
        ))

        // texto
        root.addView(section("Digitar na TV"))
        val textRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        textInput = EditText(this).apply {
            hint = "Escreva aqui e toque em Enviar"
            setHintTextColor(MUTED)
            setTextColor(Color.WHITE)
            textSize = 16f
            background = GradientDrawable().apply { setColor(BTN); cornerRadius = dp(14).toFloat() }
            setPadding(dp(14), 0, dp(14), 0)
            setSingleLine(true)
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, id, _ ->
                if (id == EditorInfo.IME_ACTION_SEND) { sendText(); true } else false
            }
        }
        textRow.addView(textInput, LinearLayout.LayoutParams(0, dp(52), 1f))
        textRow.addView(button("Enviar", ACCENT, 15f) { sendText() },
            LinearLayout.LayoutParams(dp(92), dp(52)).apply { leftMargin = dp(10) })
        addRow(root, textRow, 8)
        addRow(root, row(48,
            keyButton("⌫ Apagar", Keys.DEL, size = 15f, repeat = true),
            keyButton("↵ Enter", Keys.ENTER, size = 15f)
        ))
        root.addView(hint("Abra a busca na TV antes de enviar o texto."))

        // atalhos
        val shortcutHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        shortcutHeader.addView(section("Atalhos"), LinearLayout.LayoutParams(0, WRAP, 1f))
        shortcutHeader.addView(button("+ Novo", PANEL, 14f) { addShortcut() },
            LinearLayout.LayoutParams(dp(90), dp(38)).apply { topMargin = dp(14) })
        root.addView(shortcutHeader)
        shortcutsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        addRow(root, shortcutsBox, 8)
        root.addView(hint("Segure um atalho para apagar."))

        return ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(root)
        }
    }

    private fun section(title: String) = TextView(this).apply {
        text = title.uppercase()
        setTextColor(MUTED)
        textSize = 12f
        letterSpacing = 0.08f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(dp(2), dp(22), 0, 0)
    }

    private fun hint(t: String) = TextView(this).apply {
        text = t
        setTextColor(MUTED)
        textSize = 12f
        setPadding(dp(2), dp(6), 0, 0)
    }

    private fun button(label: String, color: Int = BTN, size: Float = 18f, onClick: (() -> Unit)? = null): TextView =
        TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            textSize = size
            background = bg(color)
            isClickable = true
            isFocusable = true
            if (onClick != null) setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    private fun keyButton(label: String, code: Int, color: Int = BTN, size: Float = 20f, repeat: Boolean = false): TextView {
        val b = button(label, color, size)
        if (repeat) repeatOnHold(b, code) else b.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            sendKey(code)
        }
        return b
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun repeatOnHold(v: View, code: Int) {
        var repeater: Runnable? = null
        v.setOnTouchListener { view, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    sendKey(code)
                    val r = object : Runnable {
                        override fun run() {
                            if (remote?.ready == true) sendKey(code)
                            ui.postDelayed(this, 110)
                        }
                    }
                    repeater = r
                    ui.postDelayed(r, 450)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    repeater?.let { ui.removeCallbacks(it) }
                    repeater = null
                }
            }
            true
        }
    }

    private fun bg(color: Int): StateListDrawable {
        val radius = dp(14).toFloat()
        val normal = GradientDrawable().apply { setColor(color); cornerRadius = radius }
        val pressed = GradientDrawable().apply { setColor(lighten(color)); cornerRadius = radius }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), pressed)
            addState(intArrayOf(), normal)
        }
    }

    private fun lighten(c: Int): Int {
        fun mix(x: Int) = x + ((255 - x) * 0.25f).toInt()
        return Color.rgb(mix(Color.red(c)), mix(Color.green(c)), mix(Color.blue(c)))
    }

    private fun row(height: Int, vararg views: View): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        views.forEachIndexed { i, v ->
            r.addView(v, LinearLayout.LayoutParams(0, dp(height), 1f).apply { if (i > 0) leftMargin = dp(10) })
        }
        return r
    }

    private fun addRow(root: LinearLayout, view: View, top: Int = 10) {
        root.addView(view, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) })
    }

    private fun padded(v: View): View = LinearLayout(this).apply {
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(v, LinearLayout.LayoutParams(MATCH, WRAP))
    }

    private fun setStatus(text: String, ok: Boolean) {
        statusText.text = text
        (statusDot.background as GradientDrawable).setColor(if (ok) GREEN else MUTED)
    }

    private fun alert(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()
}
