package com.marcelo.organizarfotos

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.MediaController
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.core.content.FileProvider
import java.io.File
import java.security.SecureRandom
import java.util.Calendar
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {

    companion object {
        private var guardadas: List<Midia>? = null
    }

    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    private val VERDE = Color.rgb(46, 160, 67)
    private val VERMELHO = Color.rgb(220, 53, 69)
    private val AZUL = Color.rgb(30, 120, 255)

    private val handler = Handler(Looper.getMainLooper())
    private val trabalho = Executors.newFixedThreadPool(3)
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 8).toInt()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private var todas: List<Midia> = emptyList()
    private var filtradas: List<Midia> = emptyList()
    private var visiveis: List<Midia> = emptyList()
    private val linhas = mutableListOf<Any>()
    private val selecionadas = mutableSetOf<String>()
    private var procurando = false
    private var jaProcurou = false
    private var servicoAtivo = false
    private var de: Date? = null
    private var ate: Date? = null
    private var grupos: List<List<Midia>>? = null
    private var tipoRepetidas = ""
    private var pastaAberta: File? = null
    private val colunas = 4
    private var lado = 200

    private lateinit var info: TextView
    private lateinit var busca: EditText
    private lateinit var botaoDe: Button
    private lateinit var botaoAte: Button
    private lateinit var situacao: Spinner
    private lateinit var adaptador: Adaptador
    private lateinit var lista: ListView
    private lateinit var faixa: LinearLayout
    private lateinit var faixaTexto: TextView

    // Gesto secreto: puxar para baixo no topo e segurar 2 segundos
    private var toqueY = -1f
    private var topoNoInicio = false
    private var puxando = false
    private val abrirCofre = Runnable { puxando = false; pedirPin { painelOcultas() } }

    // Cofre aberto fica aberto enquanto houver uso; 5 minutos sem mexer, fecha sozinho
    private val TEMPO_COFRE = 5 * 60 * 1000L
    private var ultimoMovimento = System.currentTimeMillis()
    private var visor: Dialog? = null
    private var visorVideoTocando: (() -> Boolean)? = null
    private val vigiaCofre = object : Runnable {
        override fun run() {
            if (visorVideoTocando?.invoke() == true) ultimoMovimento = System.currentTimeMillis()
            if (pastaAberta != null && System.currentTimeMillis() - ultimoMovimento >= TEMPO_COFRE) trancarCofre()
            handler.postDelayed(this, 10000)
        }
    }

    private val monitor = object : Runnable {
        override fun run() {
            if (ServicoOrganizar.rodando) {
                servicoAtivo = true
                info.text = ServicoOrganizar.status
            } else if (servicoAtivo) {
                servicoAtivo = false
                selecionadas.clear()
                val l = ServicoOrganizar.log.toString()
                aviso(ServicoOrganizar.status + (if (l.isNotBlank()) "\n\nDetalhes:\n" + l.take(3000) else ""))
                procurar()
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun prefs(): SharedPreferences = getSharedPreferences("config", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        val tema = prefs().getInt("tema", 0)
        val noite = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val escuro = when (tema) { 1 -> false; 2 -> true; else -> noite }
        setTheme(if (escuro) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        File(cacheDir, "cofre").deleteRecursively()
        File(cacheDir, "envio").deleteRecursively()
        lado = (resources.displayMetrics.widthPixels - 32) / colunas
        val tela = LinearLayout(this)
        tela.orientation = LinearLayout.VERTICAL
        tela.setPadding(16, 60, 16, 16)

        val botoes = LinearLayout(this)
        // Botões com ícone; segurando o dedo aparece o nome
        fun botao(icone: String, nome: String, acao: () -> Unit) {
            botoes.addView(Button(this).apply {
                text = icone; textSize = 20f; isAllCaps = false
                tooltipText = nome; contentDescription = nome
                setOnClickListener { acao() }
            })
        }
        // Só os mais usados ficam à mostra; o resto vai no menu ⋮
        botao("📥", "Mover p/ DCIM") { confirmarServico("mover") }
        botao("🗑️", "Excluir") { excluirSelecionadas() }
        val topo = LinearLayout(this)
        topo.setGravity(Gravity.CENTER_VERTICAL)
        topo.addView(HorizontalScrollView(this).apply { addView(botoes) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        val tresPontos = Button(this).apply {
            text = "⋮"; textSize = 22f; isAllCaps = false
            tooltipText = "Mais opções"; contentDescription = "Mais opções"
        }
        tresPontos.setOnClickListener { menuMais(tresPontos) }
        topo.addView(tresPontos)
        tela.addView(topo)

        busca = EditText(this)
        busca.hint = "Filtrar por nome"
        busca.setSingleLine(true)
        busca.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { aplicarFiltros() }
        })
        // Campo de filtro por nome fica escondido (não é usado)

        val filtros = LinearLayout(this)
        botaoDe = Button(this).apply { text = "De: —"; isAllCaps = false; setOnClickListener { escolherData(true) } }
        botaoAte = Button(this).apply { text = "Até: —"; isAllCaps = false; setOnClickListener { escolherData(false) } }
        situacao = Spinner(this)
        situacao.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("Todas", "Só vermelhas", "Só verdes"))
        situacao.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { aplicarFiltros() }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val limpar = Button(this).apply {
            text = "🧹"; textSize = 20f; isAllCaps = false
            tooltipText = "Limpar filtros"; contentDescription = "Limpar filtros"
            setOnClickListener {
                busca.setText(""); de = null; ate = null
                botaoDe.text = "De: —"; botaoAte.text = "Até: —"
                situacao.setSelection(0)
                aplicarFiltros()
            }
        }
        filtros.addView(botaoDe)
        filtros.addView(botaoAte)
        filtros.addView(situacao)
        filtros.addView(limpar)
        tela.addView(HorizontalScrollView(this).apply { addView(filtros) })

        faixa = LinearLayout(this)
        faixa.setGravity(Gravity.CENTER_VERTICAL)
        faixa.setPadding(16, 4, 16, 4)
        faixa.setBackgroundColor(Color.argb(60, 30, 120, 255))
        faixa.visibility = View.GONE
        faixaTexto = TextView(this)
        faixaTexto.textSize = 15f
        faixa.addView(faixaTexto, LinearLayout.LayoutParams(0, WRAP, 1f))
        faixa.addView(Button(this).apply { text = "✖"; textSize = 20f; tooltipText = "Sair"; contentDescription = "Sair"; setOnClickListener { sairModo() } })
        tela.addView(faixa)

        info = TextView(this).apply { textSize = 15f; setPadding(0, 10, 0, 10) }
        tela.addView(info)

        adaptador = Adaptador()
        lista = ListView(this)
        lista.adapter = adaptador
        lista.divider = null
        tela.addView(lista, LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(tela)

        guardadas?.let { todas = it; jaProcurou = true }
        aplicarFiltros()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (!temAcesso()) pedirAcesso()
        handler.post(monitor)
        handler.postDelayed(vigiaCofre, 10000)
    }

    override fun onResume() {
        super.onResume()
        if (pastaAberta != null && System.currentTimeMillis() - ultimoMovimento >= TEMPO_COFRE) trancarCofre()
        if (enviando) {
            enviando = false
            handler.removeCallbacks(limparEnvio)
            handler.postDelayed(limparEnvio, 3000)
        }
        if (!jaProcurou && temAcesso()) procurar()
    }

    // Ao sair do app o cofre continua aberto; fecha sozinho após 5 min sem uso
    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(abrirCofre)
        if (pastaAberta == null) File(cacheDir, "cofre").deleteRecursively()
    }

    private fun trancarCofre() {
        try { visor?.dismiss() } catch (_: Exception) { }
        visor = null
        visorVideoTocando = null
        File(cacheDir, "cofre").deleteRecursively()
        if (pastaAberta != null) {
            pastaAberta = null
            grupos = null
            selecionadas.clear()
            todas = guardadas ?: emptyList()
            jaProcurou = false
            aplicarFiltros()
            Toast.makeText(this, "Cofre fechado (5 min sem uso).", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(monitor)
        handler.removeCallbacks(abrirCofre)
        handler.removeCallbacks(vigiaCofre)
        trabalho.shutdownNow()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        ultimoMovimento = System.currentTimeMillis()
        if (::lista.isInitialized) gesto(e)
        return super.dispatchTouchEvent(e)
    }

    private fun gesto(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pos = IntArray(2)
                lista.getLocationOnScreen(pos)
                toqueY = if (e.rawY >= pos[1]) e.rawY else -1f
                topoNoInicio = lista.firstVisiblePosition == 0 && (lista.childCount == 0 || lista.getChildAt(0).top >= 0)
                puxando = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (toqueY < 0 || !topoNoInicio) return
                val dy = e.rawY - toqueY
                if (!puxando && dy > 250) { puxando = true; handler.postDelayed(abrirCofre, 2000) }
                else if (puxando && dy < 150) { puxando = false; handler.removeCallbacks(abrirCofre) }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                puxando = false
                toqueY = -1f
                handler.removeCallbacks(abrirCofre)
            }
        }
    }

    private fun temAcesso() = Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    private fun pedirAcesso() {
        info.text = "Permita o acesso a todos os arquivos e volte para o app."
        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
    }

    // ---------- Busca e filtros ----------
    private fun procurar() {
        if (procurando || ServicoOrganizar.rodando) return
        if (!temAcesso()) { pedirAcesso(); return }
        procurando = true
        jaProcurou = true
        val base = pastaAberta
        info.text = "Procurando arquivos..."
        Thread {
            if (base == null) try { Ferramentas.limparStatus() } catch (_: Exception) { }
            val arquivos = mutableListOf<File>()
            if (base != null) Ferramentas.coletar(base, arquivos) else Ferramentas.raizes().forEach { Ferramentas.coletar(it, arquivos) }
            val total = arquivos.size
            val res = ArrayList<Midia>(total)
            for ((k, f) in arquivos.withIndex()) {
                if (k % 25 == 0) runOnUiThread { info.text = "Lendo datas: $k de $total" }
                res.add(Midia(f, Ferramentas.dataDe(f)))
            }
            runOnUiThread {
                procurando = false
                if (base?.absolutePath == pastaAberta?.absolutePath) {
                    todas = res
                    if (base == null) guardadas = res
                    aplicarFiltros()
                } else procurar()
            }
        }.start()
    }

    private fun aplicarFiltros() {
        val texto = busca.text.toString().trim()
        val ini = de?.time
        val fim = ate?.time?.plus(86_400_000L)
        val sit = situacao.selectedItemPosition
        filtradas = todas.filter { m ->
            (texto.isEmpty() || m.arquivo.name.contains(texto, true)) &&
                (ini == null || m.data.time >= ini) &&
                (fim == null || m.data.time < fim) &&
                (sit <= 0 || (sit == 1 && !m.migrada) || (sit == 2 && m.migrada))
        }.sortedByDescending { it.data }
        if (pastaAberta == null && jaProcurou) guardadas = todas
        montarLinhas()
    }

    private fun montarLinhas() {
        linhas.clear()
        val g = grupos
        if (g != null) {
            g.forEachIndexed { k, itens ->
                linhas.add(Cabecalho("Grupo ${k + 1} — ${itens.size} itens · ${Ferramentas.tamanho(itens[0].arquivo.length())}", itens))
                itens.chunked(colunas).forEach { linhas.add(Linha(it)) }
            }
            visiveis = g.flatten()
        } else {
            filtradas.groupBy { Ferramentas.dia(it.data) }.forEach { (dia, itens) ->
                val t = "${formatarDia(dia)} — ${itens.size} " + (if (itens.size == 1) "item" else "itens")
                linhas.add(Cabecalho(t, itens))
                itens.chunked(colunas).forEach { linhas.add(Linha(it)) }
            }
            visiveis = filtradas
        }
        atualizarLista()
    }

    private fun atualizarLista() {
        val verdes = todas.count { it.migrada }
        info.text = "Total: ${todas.size} | Verdes: $verdes | Vermelhas: ${todas.size - verdes}\n" +
            "Mostrando: ${visiveis.size} | Selecionadas: ${selecionadas.size}"
        val g = grupos
        val pa = pastaAberta
        when {
            g != null -> { faixa.visibility = View.VISIBLE; faixaTexto.text = "Repetidas ($tipoRepetidas): ${g.size} grupo(s)" }
            pa != null -> { faixa.visibility = View.VISIBLE; faixaTexto.text = "🔒 Pasta oculta: ${pa.name}" }
            else -> faixa.visibility = View.GONE
        }
        adaptador.notifyDataSetChanged()
    }

    private fun sairModo() {
        if (grupos != null) {
            grupos = null
            selecionadas.clear()
            montarLinhas()
        } else if (pastaAberta != null) {
            pastaAberta = null
            File(cacheDir, "cofre").deleteRecursively()
            selecionadas.clear()
            todas = guardadas ?: emptyList()
            aplicarFiltros()
            procurar()
        }
    }

    private fun escolherData(inicio: Boolean) {
        val c = Calendar.getInstance()
        (if (inicio) de else ate)?.let { c.time = it }
        DatePickerDialog(this, { _, a, m, d ->
            val cal = Calendar.getInstance()
            cal.set(a, m, d, 0, 0, 0)
            cal.set(Calendar.MILLISECOND, 0)
            val txt = String.format("%02d/%02d/%04d", d, m + 1, a)
            if (inicio) { de = cal.time; botaoDe.text = "De: $txt" } else { ate = cal.time; botaoAte.text = "Até: $txt" }
            aplicarFiltros()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun formatarDia(d: String): String {
        val p = d.split("-")
        return if (p.size == 3) "${p[2]}/${p[1]}/${p[0]}" else d
    }

    private fun relativo(p: File): String = p.absolutePath.removePrefix(Ferramentas.raiz.absolutePath).ifEmpty { "/" }

    // ---------- Grade de fotos ----------
    private inner class Adaptador : BaseAdapter() {
        override fun getCount() = linhas.size
        override fun getItem(p: Int): Any = linhas[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(p: Int) = if (linhas[p] is Cabecalho) 0 else 1

        override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View {
            val item = linhas[p]
            if (item is Cabecalho) {
                val v = (convertView as? LinearLayout) ?: novoCabecalho()
                v.getChildAt(0).setBackgroundColor(if (item.tudoVerde) VERDE else VERMELHO)
                (v.getChildAt(1) as TextView).text = item.titulo
                val sel = v.getChildAt(2) as TextView
                val caminhos = item.itens.map { it.arquivo.absolutePath }
                val todosSel = caminhos.all { it in selecionadas }
                sel.text = if (todosSel) "☑ Desmarcar" else "☐ Selecionar"
                sel.setOnClickListener {
                    if (todosSel) selecionadas.removeAll(caminhos.toSet()) else selecionadas.addAll(caminhos)
                    atualizarLista()
                }
                return v
            }
            val linha = item as Linha
            val v = (convertView as? LinearLayout) ?: novaLinha()
            for (i in 0 until colunas) preencher(v.getChildAt(i) as FrameLayout, linha.itens.getOrNull(i))
            return v
        }
    }

    private fun novoCabecalho(): LinearLayout {
        val l = LinearLayout(this)
        l.setPadding(0, 18, 0, 6)
        l.setGravity(Gravity.CENTER_VERTICAL)
        l.addView(View(this), LinearLayout.LayoutParams(14, MATCH))
        l.addView(TextView(this).apply { textSize = 16f; setPadding(14, 4, 0, 4) }, LinearLayout.LayoutParams(0, WRAP, 1f))
        l.addView(TextView(this).apply { textSize = 14f; setTextColor(AZUL); setPadding(20, 10, 10, 10) })
        return l
    }

    private fun novaLinha(): LinearLayout {
        val l = LinearLayout(this)
        repeat(colunas) {
            val cel = FrameLayout(this)
            cel.setPadding(3, 3, 3, 3)
            val img = ImageView(this)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            cel.addView(img, FrameLayout.LayoutParams(MATCH, MATCH))
            cel.addView(View(this), FrameLayout.LayoutParams(MATCH, 10, Gravity.BOTTOM))
            val play = TextView(this)
            play.text = "▶"
            play.textSize = 28f
            play.setTextColor(Color.WHITE)
            cel.addView(play, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
            val marca = View(this)
            marca.setBackgroundColor(Color.argb(110, 30, 120, 255))
            cel.addView(marca, FrameLayout.LayoutParams(MATCH, MATCH))
            l.addView(cel, LinearLayout.LayoutParams(lado, lado))
        }
        return l
    }

    private fun preencher(cel: FrameLayout, m: Midia?) {
        if (m == null) {
            cel.visibility = View.INVISIBLE
            cel.setOnClickListener(null)
            cel.setOnLongClickListener(null)
            return
        }
        cel.visibility = View.VISIBLE
        val caminho = m.arquivo.absolutePath
        val img = cel.getChildAt(0) as ImageView
        cel.getChildAt(1).setBackgroundColor(if (m.migrada) VERDE else VERMELHO)
        cel.getChildAt(2).visibility = if (m.video) View.VISIBLE else View.GONE
        cel.getChildAt(3).visibility = if (caminho in selecionadas) View.VISIBLE else View.GONE
        img.tag = caminho
        val b = cache.get(caminho)
        if (b != null) {
            img.setImageBitmap(b)
        } else {
            img.setImageDrawable(null)
            img.setBackgroundColor(Color.DKGRAY)
            trabalho.execute {
                if (img.tag != caminho) return@execute
                val bm = Ferramentas.miniatura(m, lado)
                if (bm != null) cache.put(caminho, bm)
                runOnUiThread { if (img.tag == caminho) img.setImageBitmap(bm) }
            }
        }
        cel.setOnClickListener { if (selecionadas.isNotEmpty()) alternar(caminho) else abrir(visiveis, visiveis.indexOf(m)) }
        cel.setOnLongClickListener { alternar(caminho); true }
    }

    private fun alternar(c: String) {
        if (!selecionadas.remove(c)) selecionadas.add(c)
        atualizarLista()
    }
        // ---------- Visualizar (com setinhas) ----------
    private fun abrir(lista: List<Midia>, inicio: Int, naLixeira: Boolean = false) {
        if (lista.isEmpty()) return
        val itens = lista.toMutableList()
        var pos = inicio.coerceIn(0, itens.size - 1)
        var video: VideoView? = null
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val tela = object : LinearLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                ultimoMovimento = System.currentTimeMillis()
                return super.dispatchTouchEvent(ev)
            }
        }
        tela.orientation = LinearLayout.VERTICAL
        tela.setBackgroundColor(Color.BLACK)
        visor = d
        visorVideoTocando = { video?.isPlaying == true }
        val area = FrameLayout(this)
        tela.addView(area, LinearLayout.LayoutParams(MATCH, 0, 1f))
        val contador = TextView(this)
        contador.setTextColor(Color.LTGRAY)
        contador.setPadding(30, 10, 30, 0)
        tela.addView(contador)
        val texto = TextView(this)
        texto.setTextColor(Color.WHITE)
        texto.textSize = 14f
        texto.setPadding(30, 10, 30, 10)
        val rolagem = ScrollView(this)
        rolagem.addView(texto)
        tela.addView(rolagem, LinearLayout.LayoutParams(MATCH, (resources.displayMetrics.heightPixels * 0.25).toInt()))

        fun mostrar() {
            video?.stopPlayback()
            video = null
            area.removeAllViews()
            val m = itens[pos]
            contador.text = "${pos + 1} de ${itens.size}"
            if (m.video) {
                val v = VideoView(this)
                val mc = MediaController(this)
                mc.setAnchorView(v)
                v.setMediaController(mc)
                v.setVideoPath(m.arquivo.absolutePath)
                v.setOnPreparedListener { v.start() }
                area.addView(v, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
                video = v
            } else {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                area.addView(iv, FrameLayout.LayoutParams(MATCH, MATCH))
                val tam = resources.displayMetrics.widthPixels
                Thread {
                    val b = try { Ferramentas.carregarImagem(m.arquivo, tam) } catch (_: Exception) { null }
                    runOnUiThread { if (itens.getOrNull(pos) === m) iv.setImageBitmap(b) }
                }.start()
            }
            texto.text = "Carregando informações..."
            Thread {
                val s = Ferramentas.informacoes(m)
                runOnUiThread { if (itens.getOrNull(pos) === m) texto.text = s }
            }.start()
        }

        val barra = LinearLayout(this)
        fun botaoBarra(t: String, acao: () -> Unit) {
            barra.addView(Button(this).apply { text = t; isAllCaps = false; textSize = 20f; setOnClickListener { acao() } },
                LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        botaoBarra("◀") { if (pos > 0) { pos--; mostrar() } }
        botaoBarra("▶") { if (pos < itens.size - 1) { pos++; mostrar() } }
        if (!naLixeira) {
            botaoBarra("📤") { encaminhar(listOf(itens[pos])) }
            botaoBarra("🗑️") {
                confirmar("Mandar para a lixeira do app?") {
                    video?.stopPlayback()
                    video = null
                    val m = itens[pos]
                    mandarParaLixeira(listOf(m))
                    itens.removeAt(pos)
                    if (itens.isEmpty()) d.dismiss()
                    else {
                        if (pos >= itens.size) pos = itens.size - 1
                        mostrar()
                    }
                }
            }
        }
        botaoBarra("✖") { d.dismiss() }
        tela.addView(barra)
        d.setOnDismissListener {
            video?.stopPlayback()
            if (visor === d) { visor = null; visorVideoTocando = null }
        }
        mostrar()
        d.setContentView(tela)
        d.show()
    }

    // ---------- Encaminhar ----------
    private fun encaminharSelecionadas() {
        if (selecionadas.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto)."); return }
        encaminhar(todas.filter { it.arquivo.absolutePath in selecionadas })
    }

    // Encaminhar: faz uma cópia temporária (com barra de progresso), envia a cópia
    // e depois apaga a cópia de vez. O original não é tocado.
    private fun pastaEnvio() = File(cacheDir, "envio")
    private val limparEnvio = Runnable { pastaEnvio().deleteRecursively() }
    private var enviando = false

    private fun encaminhar(itens: List<Midia>) {
        if (itens.isEmpty()) return
        handler.removeCallbacks(limparEnvio)
        val total = itens.sumOf { it.arquivo.length() }.coerceAtLeast(1L)
        val barra = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0 }
        val texto = TextView(this).apply { text = "Preparando 1 de ${itens.size} — 0%"; setPadding(0, 0, 0, 24) }
        val caixa = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(texto)
            addView(barra)
        }
        val cancelado = AtomicBoolean(false)
        val janela = AlertDialog.Builder(this)
            .setTitle("Preparando para encaminhar")
            .setView(caixa)
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> cancelado.set(true) }
            .show()
        Thread {
            val pasta = pastaEnvio()
            pasta.deleteRecursively()
            pasta.mkdirs()
            val uris = ArrayList<Uri>()
            val enviados = ArrayList<Midia>()
            var feito = 0L
            var falhas = 0
            var ultimo = 0L
            itens.forEachIndexed { i, m ->
                if (cancelado.get()) return@forEachIndexed
                val destino = File(File(pasta, i.toString()), m.arquivo.name)
                try {
                    destino.parentFile?.mkdirs()
                    m.arquivo.inputStream().use { inp ->
                        destino.outputStream().use { out ->
                            val buf = ByteArray(256 * 1024)
                            while (true) {
                                if (cancelado.get()) throw java.io.IOException("cancelado")
                                val n = inp.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                feito += n
                                val agora = System.currentTimeMillis()
                                if (agora - ultimo > 200) {
                                    ultimo = agora
                                    val pct = (feito * 100 / total).toInt().coerceIn(0, 100)
                                    val num = i + 1
                                    runOnUiThread { barra.progress = pct; texto.text = "Preparando $num de ${itens.size} — $pct%" }
                                }
                            }
                        }
                    }
                    uris.add(FileProvider.getUriForFile(this@MainActivity, "com.marcelo.organizarfotos.envio", destino))
                    enviados.add(m)
                } catch (_: Exception) {
                    destino.delete()
                    if (!cancelado.get()) falhas++
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                try { janela.dismiss() } catch (_: Exception) { }
                when {
                    cancelado.get() -> pasta.deleteRecursively()
                    uris.isEmpty() -> { pasta.deleteRecursively(); aviso("Não consegui preparar para encaminhar.") }
                    else -> {
                        if (falhas > 0) Toast.makeText(this, "$falhas item(ns) não puderam ser preparados.", Toast.LENGTH_LONG).show()
                        compartilhar(enviados, uris)
                    }
                }
            }
        }.start()
    }

    private fun compartilhar(itens: List<Midia>, lista: List<Uri>) {
        val tipo = when {
            itens.all { it.video } -> "video/*"
            itens.none { it.video } -> "image/*"
            else -> "*/*"
        }
        val i = if (lista.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, lista[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(lista))
        i.type = tipo
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val abrir = {
            enviando = true
            startActivity(Intent.createChooser(i, "Encaminhar para"))
        }
        val doCofre = itens.any {
            val c = it.arquivo.absolutePath
            c.startsWith(File(cacheDir, "cofre").absolutePath) || c.startsWith(Ferramentas.cofre.absolutePath)
        }
        if (!doCofre) abrir()
        else AlertDialog.Builder(this)
            .setTitle("Visualização única")
            .setMessage("No WhatsApp, antes de enviar, toque no 1 (ao lado do botão Enviar) para mandar em visualização única.\n\nFunciona com 1 foto ou 1 vídeo por vez.")
            .setPositiveButton("Entendi") { _, _ -> abrir() }
            .setNegativeButton("Cancelar") { _, _ -> pastaEnvio().deleteRecursively() }
            .setCancelable(false)
            .show()
    }

    // ---------- Mover / Renomear ----------
    private fun iniciarServico(acao: String, alvo: List<Midia>, destino: File?) {
        if (ServicoOrganizar.rodando) { aviso("Já tem um processo rodando."); return }
        if (pastaAberta?.absolutePath == pastaDecifrada().absolutePath) { aviso("Na pasta protegida dá só pra ver e excluir. Para tirar as fotos daqui, use Desocultar."); return }
        if (alvo.isEmpty()) { aviso("Nada para fazer."); return }
        ServicoOrganizar.fila = alvo
        ServicoOrganizar.acao = acao
        ServicoOrganizar.destino = destino
        startForegroundService(Intent(this, ServicoOrganizar::class.java))
    }

    private fun confirmarServico(acao: String) {
        if (ServicoOrganizar.rodando) { aviso("Já tem um processo rodando."); return }
        val base = if (selecionadas.isNotEmpty()) todas.filter { it.arquivo.absolutePath in selecionadas } else filtradas
        val alvo = base.filter { !it.migrada }
        val nome = if (acao == "mover") "mover" else "renomear"
        if (alvo.isEmpty()) { aviso("Nenhum arquivo vermelho para $nome."); return }
        val msg = if (acao == "mover")
            "Mover ${alvo.size} arquivo(s) para o DCIM, em pastas por data, já renomeando?\n\nAs verdes não são mexidas."
        else
            "Renomear ${alvo.size} arquivo(s) na própria pasta, com data + letras?\n\nAs verdes não são mexidas."
        confirmar(msg) { iniciarServico(acao, alvo, null) }
    }

    private fun moverParaPasta() {
        if (selecionadas.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto)."); return }
        val alvo = todas.filter { it.arquivo.absolutePath in selecionadas }
        AlertDialog.Builder(this)
            .setTitle("Mover ${alvo.size} item(ns) para:")
            .setItems(arrayOf("DCIM, em pastas por data", "Escolher uma pasta...")) { _, i ->
                if (i == 0) {
                    val vermelhas = alvo.filter { !it.migrada }
                    if (vermelhas.isEmpty()) aviso("As selecionadas já estão organizadas.")
                    else confirmar("Mover ${vermelhas.size} item(ns) para o DCIM, em pastas por data, renomeando?") { iniciarServico("mover", vermelhas, null) }
                } else {
                    escolherPasta("Mover aqui", Ferramentas.raiz) { p ->
                        confirmar("Mover ${alvo.size} item(ns) para ${relativo(p)}, renomeando com data + letras?") { iniciarServico("pasta", alvo, p) }
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // Menu dos três pontinhos (canto superior direito)
    private fun menuMais(ancora: View) {
        val opcoes: List<Pair<String, () -> Unit>> = listOf(
            "🔍  Procurar" to { procurar() },
            "📤  Encaminhar" to { encaminharSelecionadas() },
            "🔒  Especial" to { moverEspecial() },
            "📂  Mover para..." to { moverParaPasta() },
            "✏️  Renomear" to { confirmarServico("renomear") },
            "👥  Repetidas" to { menuRepetidas() },
            "♻️  Lixeira" to { abrirLixeira() },
            "🌓  Tema" to { escolherTema() },
            "⬇️  Verificar atualização" to { verificarAtualizacao() },
            "❎  Limpar seleção" to { selecionadas.clear(); atualizarLista() }
        )
        val p = PopupMenu(this, ancora)
        opcoes.forEachIndexed { i, o -> p.menu.add(0, i, i, o.first) }
        p.setOnMenuItemClickListener { opcoes[it.itemId].second(); true }
        p.show()
    }

    // Botão Especial: manda as selecionadas para DCIM/nudes, renomeando com data + letras
    private fun moverEspecial() {
        if (selecionadas.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto)."); return }
        val alvo = todas.filter { it.arquivo.absolutePath in selecionadas }
        val pasta = Ferramentas.pastaEspecial()
        if (pasta == null) { aviso("Não consegui preparar a pasta oculta nudes."); return }
        confirmar("Mover ${alvo.size} item(ns) para a pasta oculta nudes (protegida por senha), renomeando com data + letras?") { iniciarServico("pasta", alvo, pasta) }
    }

    private fun escolherPasta(botao: String, atual: File, aoEscolher: (File) -> Unit) {
        val subs = Ferramentas.subpastas(atual)
        val ehRaiz = atual.absolutePath == Ferramentas.raiz.absolutePath
        val nomes = mutableListOf<String>()
        if (!ehRaiz) nomes.add("⬆ Voltar")
        subs.forEach { nomes.add("📁 " + it.name) }
        AlertDialog.Builder(this)
            .setTitle("📂 " + relativo(atual))
            .setItems(nomes.toTypedArray()) { _, i ->
                if (!ehRaiz && i == 0) escolherPasta(botao, atual.parentFile ?: Ferramentas.raiz, aoEscolher)
                else escolherPasta(botao, subs[if (ehRaiz) i else i - 1], aoEscolher)
            }
            .setPositiveButton(botao) { _, _ -> aoEscolher(atual) }
            .setNeutralButton("Nova pasta") { _, _ -> novaPasta(atual) { nova -> escolherPasta(botao, nova, aoEscolher) } }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun novaPasta(pai: File, depois: (File) -> Unit) {
        val campo = EditText(this)
        campo.hint = "nome da pasta"
        campo.setSingleLine(true)
        AlertDialog.Builder(this)
            .setTitle("Nova pasta em " + relativo(pai))
            .setView(caixa(campo))
            .setPositiveButton("Criar") { _, _ ->
                val nome = campo.text.toString().trim()
                if (nome.isEmpty() || nome.contains("/") || nome.startsWith(".")) { aviso("Nome inválido."); return@setPositiveButton }
                val nova = File(pai, nome)
                if (nova.exists() || nova.mkdirs()) depois(nova) else aviso("Não consegui criar a pasta.")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Repetidas ----------
    private fun menuRepetidas() {
        val opcoes = mutableListOf("Arquivos idênticos", "Fotos parecidas")
        if (grupos != null) opcoes.add("Sair das repetidas")
        AlertDialog.Builder(this)
            .setTitle("Procurar repetidas em ${filtradas.size} itens")
            .setItems(opcoes.toTypedArray()) { _, i ->
                when (i) {
                    0 -> buscarIdenticas()
                    1 -> buscarParecidas()
                    else -> sairModo()
                }
            }
            .show()
    }

    private fun buscarIdenticas() {
        if (procurando) return
        procurando = true
        val base = filtradas
        Thread {
            val candidatos = base.groupBy { it.arquivo.length() }.values.filter { it.size > 1 }
            val total = candidatos.sumOf { it.size }
            var feitos = 0
            val res = mutableListOf<List<Midia>>()
            for (g in candidatos) {
                val porHash = g.groupBy { m ->
                    feitos++
                    val f = feitos
                    if (f % 10 == 0) runOnUiThread { info.text = "Comparando arquivos: $f de $total" }
                    try { Ferramentas.md5(m.arquivo) } catch (_: Exception) { m.arquivo.absolutePath }
                }
                res.addAll(porHash.values.filter { it.size > 1 })
            }
            runOnUiThread { procurando = false; mostrarRepetidas(res, "idênticas") }
        }.start()
    }

    private fun buscarParecidas() {
        if (procurando) return
        procurando = true
        val base = filtradas
        Thread {
            val fotos = base.filter { !it.video }
            val hashes = ArrayList<Pair<Midia, Long>>()
            for ((k, m) in fotos.withIndex()) {
                if (k % 10 == 0) runOnUiThread { info.text = "Analisando fotos: $k de ${fotos.size}" }
                try { Ferramentas.dHash(m.arquivo)?.let { hashes.add(m to it) } } catch (_: Exception) { }
            }
            val usado = BooleanArray(hashes.size)
            val res = mutableListOf<List<Midia>>()
            for (i in hashes.indices) {
                if (usado[i]) continue
                usado[i] = true
                val g = mutableListOf(hashes[i].first)
                for (j in i + 1 until hashes.size) {
                    if (!usado[j] && java.lang.Long.bitCount(hashes[i].second xor hashes[j].second) <= 8) {
                        g.add(hashes[j].first)
                        usado[j] = true
                    }
                }
                if (g.size > 1) res.add(g)
            }
            runOnUiThread { procurando = false; mostrarRepetidas(res, "parecidas") }
        }.start()
    }

    private fun mostrarRepetidas(res: List<List<Midia>>, tipo: String) {
        if (res.isEmpty()) { aviso("Nenhuma repetida encontrada."); atualizarLista(); return }
        grupos = res
        tipoRepetidas = tipo
        selecionadas.clear()
        montarLinhas()
        aviso("Achei ${res.size} grupo(s). Em cada grupo, selecione as que quer apagar e toque em Excluir. Para voltar, toque em Sair.")
    }

    // ---------- Excluir e lixeira ----------
    private fun excluirSelecionadas() {
        if (selecionadas.isEmpty()) { aviso("Segure o dedo numa foto para selecionar e depois toque em Excluir."); return }
        val alvo = todas.filter { it.arquivo.absolutePath in selecionadas }
        confirmar("Mandar ${alvo.size} item(ns) para a lixeira do app?") { mandarParaLixeira(alvo) }
    }

    private fun mandarParaLixeira(alvo: List<Midia>) {
        info.text = "Mandando ${alvo.size} item(ns) para a lixeira..."
        Thread {
            val feitos = mutableSetOf<String>()
            var falhas = 0
            for (m in alvo) {
                val c = m.arquivo.absolutePath
                val enc = encDe(m.arquivo)
                try {
                    if (enc != null) { if (Ferramentas.paraLixeira(enc)) { m.arquivo.delete(); feitos.add(c) } else falhas++ }
                    else if (Ferramentas.paraLixeira(m.arquivo)) feitos.add(c) else falhas++
                } catch (_: Exception) { falhas++ }
            }
            if (feitos.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, feitos.toTypedArray(), null, null)
            runOnUiThread {
                todas = todas.filter { it.arquivo.absolutePath !in feitos }
                grupos = grupos?.map { g -> g.filter { it.arquivo.absolutePath !in feitos } }?.filter { it.size > 1 }
                selecionadas.removeAll(feitos)
                aplicarFiltros()
                if (falhas > 0) aviso("$falhas item(ns) não puderam ir para a lixeira.")
            }
        }.start()
    }

    private fun abrirLixeira() {
        val itens = Ferramentas.itensLixeira()
        if (itens.isEmpty()) { aviso("A lixeira está vazia."); return }
        val nomes = itens.map { (f, o) -> f.name.substringAfter('_') + "\n   de: " + (File(o).parent ?: "") }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Lixeira (${itens.size})")
            .setItems(nomes) { _, i -> opcoesItemLixeira(itens[i].first, itens[i].second) }
            .setPositiveButton("Restaurar tudo") { _, _ -> restaurarItens(itens) }
            .setNeutralButton("Esvaziar") { _, _ ->
                confirmar("Apagar DE VEZ ${itens.size} item(ns)? Não tem volta.") { esvaziar(itens.map { it.first }) }
            }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun opcoesItemLixeira(f: File, original: String) {
        AlertDialog.Builder(this)
            .setTitle(f.name.substringAfter('_'))
            .setItems(arrayOf("Ver", "Restaurar", "Apagar de vez")) { _, i ->
                when (i) {
                    0 -> abrir(listOf(Midia(f, Ferramentas.dataDe(f))), 0, true)
                    1 -> restaurarItens(listOf(f to original))
                    2 -> confirmar("Apagar de vez? Não tem volta.") { esvaziar(listOf(f)) }
                }
            }
            .show()
    }

    private fun restaurarItens(itens: List<Pair<File, String>>) {
        Thread {
            val novos = mutableListOf<String>()
            var falhas = 0
            for ((f, o) in itens) {
                try { val d = Ferramentas.restaurar(f, o); if (d != null) novos.add(d.absolutePath) else falhas++ } catch (_: Exception) { falhas++ }
            }
            if (novos.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, novos.toTypedArray(), null, null)
            runOnUiThread {
                aviso("Restaurados: ${novos.size}" + (if (falhas > 0) "\nFalhas: $falhas" else ""))
                jaProcurou = false
                procurar()
            }
        }.start()
    }

    private fun esvaziar(arquivos: List<File>) {
        Thread {
            Ferramentas.apagarDeVez(arquivos)
            runOnUiThread { aviso("Apagado(s) de vez: ${arquivos.size}") }
        }.start()
    }

    // ---------- Atualização (baixa o APK novo do GitHub e abre a instalação) ----------
    private fun verificarAtualizacao() {
        val versaoAtual = try { packageManager.getPackageInfo(packageName, 0).longVersionCode } catch (_: Exception) { 0L }
        info.text = "Verificando atualização..."
        Thread {
            var nova = 0L
            var link: String? = null
            var erro = false
            try {
                val c = java.net.URL("https://api.github.com/repos/marcelomartins78/organizarfotos/releases/latest").openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 15000
                c.readTimeout = 15000
                c.setRequestProperty("Accept", "application/vnd.github+json")
                val j = org.json.JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                nova = j.optString("tag_name").removePrefix("v").toLongOrNull() ?: 0L
                val assets = j.optJSONArray("assets")
                if (assets != null) for (k in 0 until assets.length()) {
                    val a = assets.getJSONObject(k)
                    if (a.optString("name").endsWith(".apk")) { link = a.optString("browser_download_url"); break }
                }
            } catch (_: Exception) { erro = true }
            runOnUiThread {
                info.text = ""
                when {
                    erro -> aviso("Não consegui verificar. Confira a internet e tente de novo.")
                    link == null || nova <= versaoAtual -> aviso("O app já está na versão mais nova (versão $versaoAtual).")
                    else -> confirmar("Tem versão nova ($nova). Você está na $versaoAtual.\n\nBaixar e atualizar agora? Nada do cofre é perdido.") { baixarAtualizacao(link!!) }
                }
            }
        }.start()
    }

    private fun baixarAtualizacao(link: String) {
        val barra = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0 }
        val texto = TextView(this).apply { text = "Baixando... 0%"; setPadding(0, 0, 0, 24) }
        val caixaP = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(texto)
            addView(barra)
        }
        val cancelado = AtomicBoolean(false)
        val janela = AlertDialog.Builder(this)
            .setTitle("Atualizando o app")
            .setView(caixaP)
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> cancelado.set(true) }
            .show()
        Thread {
            val pasta = File(cacheDir, "atualizacao")
            pasta.deleteRecursively()
            pasta.mkdirs()
            val apk = File(pasta, "organizar-fotos.apk")
            var ok = false
            try {
                val c = java.net.URL(link).openConnection() as java.net.HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15000
                c.readTimeout = 30000
                val total = c.contentLengthLong
                var feito = 0L
                var ultimo = 0L
                c.inputStream.use { inp ->
                    apk.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelado.get()) throw java.io.IOException("cancelado")
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            feito += n
                            val agora = System.currentTimeMillis()
                            if (total > 0 && agora - ultimo > 200) {
                                ultimo = agora
                                val pct = (feito * 100 / total).toInt().coerceIn(0, 100)
                                runOnUiThread { barra.progress = pct; texto.text = "Baixando... $pct%" }
                            }
                        }
                    }
                }
                ok = apk.length() > 0
            } catch (_: Exception) { apk.delete() }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                try { janela.dismiss() } catch (_: Exception) { }
                if (cancelado.get()) { pasta.deleteRecursively(); return@runOnUiThread }
                if (!ok) { aviso("Não consegui baixar a atualização."); return@runOnUiThread }
                instalarApk(apk)
            }
        }.start()
    }

    private fun instalarApk(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            aviso("Libere \"Instalar apps desconhecidos\" para o Organizar Fotos na tela que vai abrir, volte e toque de novo em Verificar atualização.")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val uri = FileProvider.getUriForFile(this, "com.marcelo.organizarfotos.envio", apk)
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
    }

    // ---------- Tema ----------
    private fun escolherTema() {
        val atual = prefs().getInt("tema", 0)
        AlertDialog.Builder(this)
            .setTitle("Tema")
            .setSingleChoiceItems(arrayOf("Seguir o celular", "Claro", "Escuro"), atual) { dlg, i ->
                prefs().edit().putInt("tema", i).apply()
                dlg.dismiss()
                recreate()
            }
            .show()
    }

    // ---------- Senha e pastas ocultas ----------
    private fun caixa(vararg vs: View): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.setPadding(60, 20, 60, 0)
        vs.forEach { l.addView(it) }
        return l
    }

    private fun campoPin(dica: String): EditText {
        val c = EditText(this)
        c.hint = dica
        c.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        c.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(4))
        c.textSize = 24f
        c.setGravity(Gravity.CENTER)
        return c
    }

    private fun gerarCodigo(): String {
        val letras = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        val r = SecureRandom()
        return (1..8).map { letras[r.nextInt(letras.length)] }.joinToString("")
    }

    private fun pedirPin(depois: () -> Unit) {
        if (prefs().getString("pin", null) == null) { criarPin(depois); return }
        val campo = campoPin("senha")
        AlertDialog.Builder(this)
            .setTitle("🔒 Senha")
            .setView(caixa(campo))
            .setPositiveButton("Entrar") { _, _ ->
                if (Ferramentas.resumo("ofz:" + campo.text.toString()) == prefs().getString("pin", "")) depois()
                else aviso("Senha errada.")
            }
            .setNeutralButton("Esqueci a senha") { _, _ -> recuperar(depois) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun criarPin(depois: () -> Unit) {
        val c1 = campoPin("nova senha")
        val c2 = campoPin("repita a senha")
        AlertDialog.Builder(this)
            .setTitle("Criar senha (4 números)")
            .setView(caixa(c1, c2))
            .setPositiveButton("Salvar") { _, _ ->
                val a = c1.text.toString()
                val b = c2.text.toString()
                if (a.length != 4 || a != b) { aviso("A senha precisa ter 4 números e as duas precisam ser iguais."); return@setPositiveButton }
                val codigo = gerarCodigo()
                prefs().edit()
                    .putString("pin", Ferramentas.resumo("ofz:" + a))
                    .putString("rec", Ferramentas.resumo("rec:" + codigo))
                    .apply()
                AlertDialog.Builder(this)
                    .setTitle("Código de recuperação")
                    .setMessage("Anote e guarde este código em lugar seguro. Ele serve para criar uma senha nova se você esquecer:\n\n${codigo.take(4)}-${codigo.drop(4)}")
                    .setCancelable(false)
                    .setPositiveButton("Já anotei") { _, _ -> depois() }
                    .show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun recuperar(depois: () -> Unit) {
        val campo = EditText(this)
        campo.hint = "código de recuperação"
        campo.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        AlertDialog.Builder(this)
            .setTitle("Recuperar senha")
            .setView(caixa(campo))
            .setPositiveButton("Continuar") { _, _ ->
                val c = campo.text.toString().uppercase().replace("-", "").replace(" ", "")
                if (Ferramentas.resumo("rec:" + c) == prefs().getString("rec", "")) criarPin(depois)
                else aviso("Código errado.")
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun painelOcultas() {
        val pastas = Ferramentas.pastasOcultas()
        val b = AlertDialog.Builder(this).setTitle("🔒 Pastas ocultas (${pastas.size})")
        if (pastas.isEmpty()) b.setMessage("Nenhuma pasta oculta ainda.")
        else b.setItems(pastas.map { (f, o) -> "🔒 ${f.name}\n   era: " + relativo(File(o).parentFile ?: Ferramentas.raiz) }.toTypedArray()) { _, i ->
            opcoesOculta(pastas[i].first, pastas[i].second)
        }
        b.setPositiveButton("Esconder outra pasta?") { _, _ -> escolherOcultar() }
            .setNeutralButton("Trocar senha") { _, _ -> criarPin { aviso("Senha trocada.") } }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun opcoesOculta(f: File, original: String) {
        AlertDialog.Builder(this)
            .setTitle(f.name)
            .setItems(arrayOf("Ver fotos", "Desocultar")) { _, i ->
                if (i == 0 && Ferramentas.ehEspecial(f)) abrirEspecial(f)
                else if (i == 0) {
                    grupos = null
                    selecionadas.clear()
                    pastaAberta = f
                    procurar()
                } else confirmar("Desocultar “${f.name}”? Ela volta para " + relativo(File(original).parentFile ?: Ferramentas.raiz) + " e aparece de novo na Galeria.") {
                    desocultar(f, original)
                }
            }
            .show()
    }

    // Pasta protegida: abre uma cópia legível só dentro do app, apagada ao sair
    private fun pastaDecifrada() = File(cacheDir, "cofre/nudes")

    private fun encDe(f: File): File? =
        if (f.parentFile?.absolutePath == pastaDecifrada().absolutePath)
            File(File(Ferramentas.cofre, "nudes"), f.name + "." + Ferramentas.EXT) else null

    private fun abrirEspecial(f: File) {
        info.text = "Abrindo pasta protegida..."
        Thread {
            var falhas = 0
            val alvo = pastaDecifrada()
            alvo.deleteRecursively()
            alvo.mkdirs()
            try { Ferramentas.trancarPendentes() } catch (_: Exception) { }
            val abertas = f.listFiles()?.count { it.isFile && Ferramentas.ehMidia(it) } ?: 0
            val protegidas = f.listFiles()?.count { it.isFile && it.extension == Ferramentas.EXT } ?: 0
            f.listFiles()?.filter { it.isFile && it.extension == Ferramentas.EXT }?.forEach { e ->
                val normal = File(alvo, e.nameWithoutExtension)
                try { Ferramentas.descriptografar(e, normal) } catch (_: Exception) { normal.delete(); falhas++ }
            }
            runOnUiThread {
                grupos = null
                selecionadas.clear()
                pastaAberta = alvo
                procurar()
                if (falhas > 0) aviso("$falhas arquivo(s) não puderam ser abertos.")
                else if (protegidas == 0 && abertas == 0) aviso("A pasta protegida está vazia.")
                else if (abertas > 0) aviso("$abertas arquivo(s) ainda não foram protegidos. Eles continuam guardados na pasta, sem perder nada.")
            }
        }.start()
    }

    private fun escolherOcultar() {
        escolherPasta("Ocultar esta", Ferramentas.raiz) { p ->
            val c = p.absolutePath
            if (c == Ferramentas.raiz.absolutePath || c == Ferramentas.dcim.absolutePath ||
                c.startsWith(File(Ferramentas.raiz, "Android").absolutePath)) {
                aviso("Essa pasta não pode ser ocultada.")
            } else confirmar("Ocultar a pasta “${p.name}” e tudo que tem dentro? Ela some da Galeria e do Google Fotos deste celular.") {
                info.text = "Ocultando..."
                Thread {
                    val antigos = try { Ferramentas.ocultarPasta(p) } catch (_: Exception) { null }
                    if (antigos != null && antigos.isNotEmpty())
                        MediaScannerConnection.scanFile(this@MainActivity, antigos.toTypedArray(), null, null)
                    runOnUiThread {
                        if (antigos == null) aviso("Não consegui ocultar a pasta.")
                        else {
                            aviso("Pasta ocultada.")
                            jaProcurou = false
                            procurar()
                        }
                    }
                }.start()
            }
        }
    }

    private fun desocultar(f: File, original: String) {
        Thread {
            val dest = try { Ferramentas.desocultar(f, original) } catch (_: Exception) { null }
            if (dest != null) {
                val novos = dest.walkTopDown().filter { it.isFile && Ferramentas.ehMidia(it) }.map { it.absolutePath }.toList()
                if (novos.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, novos.toTypedArray(), null, null)
            }
            runOnUiThread {
                if (dest == null) aviso("Não consegui desocultar.")
                else {
                    aviso("Pasta de volta em " + relativo(dest.parentFile ?: Ferramentas.raiz) + ".")
                    if (pastaAberta?.absolutePath == f.absolutePath) pastaAberta = null
                    jaProcurou = false
                    procurar()
                }
            }
        }.start()
    }

    // ---------- Janelas simples ----------
    private fun confirmar(msg: String, acao: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(msg)
            .setPositiveButton("Sim") { _, _ -> acao() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun aviso(msg: String) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("OK", null).show()
    }
}
