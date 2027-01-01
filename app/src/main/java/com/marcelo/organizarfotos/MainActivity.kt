package com.marcelo.organizarfotos

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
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
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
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
import kotlin.math.abs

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
    private var esperando = -1
    private var automatico = false
    private var verificandoWhats = false
    private var perguntouFora = false
    // Enquanto o outro app (WhatsApp etc.) recebe a foto, a cópia usada para encaminhar não é apagada.
    // O cofre tranca sempre ao sair do app, mesmo encaminhando.
    private var compartilhando = false
    private var visivel = false
    // Foto aberta em tela cheia: fecha ao sair do app (não pode ficar uma foto do cofre à mostra)
    private var visualizador: Dialog? = null

    // Cofre aberto fica aberto enquanto houver uso; 5 minutos sem mexer, fecha sozinho
    private val TEMPO_COFRE = 5 * 60 * 1000L
    private var ultimoMovimento = System.currentTimeMillis()
    private var videoTocando: (() -> Boolean)? = null
    private var avisarVisuUnica = false
    private val vigiaCofre = object : Runnable {
        override fun run() {
            if (videoTocando?.invoke() == true) ultimoMovimento = System.currentTimeMillis()
            if (pastaAberta != null && System.currentTimeMillis() - ultimoMovimento >= TEMPO_COFRE) trancarCofre()
            handler.postDelayed(this, 10000)
        }
    }
    private var de: Date? = null
    private var ate: Date? = null
    private var grupos: List<List<Midia>>? = null
    private var tipoRepetidas = ""
    private var pastaAberta: File? = null
    private var pastasDoCofre: List<PastaCofre> = emptyList()
    // Pastas do cofre selecionadas (segurando o dedo), para mover ou excluir várias de uma vez
    private val pastasSel = mutableSetOf<String>()
    // Pinça: 0 = por dia (4 por linha), 1 = por mês, 2 = por ano, 3 = tudo junto
    private val NIVEIS = intArrayOf(4, 6, 8, 10)
    private var nivel = 0
    private var colunas = 4
    private var lado = 200
    private var fatorPinca = 1f
    private var cancelouToque = false
    private val meses = arrayOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")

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
    private val abrirCofre = Runnable { puxando = false; pedirPin { abrirCofreRaiz() } }

    private val monitor = object : Runnable {
        override fun run() {
            if (ServicoOrganizar.rodando) {
                if (esperando < 0) esperando = ServicoOrganizar.rodadas
                info.text = ServicoOrganizar.status
            } else if (esperando >= 0 && ServicoOrganizar.rodadas > esperando) {
                esperando = -1
                selecionadas.clear()
                val l = ServicoOrganizar.log.toString()
                if (automatico) {
                    automatico = false
                    if (l.isNotBlank()) aviso("Algumas fotos do WhatsApp não foram para o cofre.\n\nDetalhes:\n" + l.take(3000))
                    else if (ServicoOrganizar.feitos > 0) aviso("🔒 ${ServicoOrganizar.feitos} foto(s) do WhatsApp que pareciam nudes foram para Cofre › Recentes.\n\nSe alguma não for, abra o cofre, selecione e use \"Devolver p/ galeria\".")
                } else aviso(ServicoOrganizar.status + (if (l.isNotBlank()) "\n\nDetalhes:\n" + l.take(3000) else ""))
                procurar()
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun prefs(): SharedPreferences = getSharedPreferences("config", MODE_PRIVATE)
    private fun arquivoDatas() = File(filesDir, "datas.txt")

    override fun onCreate(savedInstanceState: Bundle?) {
        val tema = prefs().getInt("tema", 0)
        val noite = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val escuro = when (tema) { 1 -> false; 2 -> true; else -> noite }
        setTheme(if (escuro) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        File(cacheDir, "cofre").deleteRecursively()
        File(cacheDir, "compartilhar").deleteRecursively()
        nivel = prefs().getInt("nivel", 0).coerceIn(0, NIVEIS.size - 1)
        colunas = NIVEIS[nivel]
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
        // A linha de filtros (De, Até, Todas, limpar) não aparece mais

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
        // Mostra na hora as fotos da última vez, enquanto confere o que mudou
        if (guardadas == null) Thread {
            val rapida = Ferramentas.lerDatas(arquivoDatas()).map { (c, g) -> Midia(File(c), Date(g.data)) }
            runOnUiThread { if (rapida.isNotEmpty() && todas.isEmpty() && pastaAberta == null) { todas = rapida; aplicarFiltros() } }
        }.start()

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        if (!temAcesso()) pedirAcesso()
        handler.post(monitor)
        handler.postDelayed(vigiaCofre, 10000)
    }

    override fun onResume() {
        super.onResume()
        visivel = true
        if (pastaAberta != null && System.currentTimeMillis() - ultimoMovimento >= TEMPO_COFRE) trancarCofre()
        // Voltou do WhatsApp/Instagram: o envio já pegou a cópia, então ela pode sumir
        if (compartilhando) File(cacheDir, "compartilhar").deleteRecursively()
        compartilhando = false
        if (!temAcesso()) return
        if (!verificandoWhats && pastaAberta == null && !ServicoOrganizar.rodando && esperando < 0) { if (!oferecerVoltaAoCofre()) protegerWhatsApp() }
        else if (!jaProcurou) procurar()
    }

    // Se alguma pasta do cofre ficou fora dele (ex.: DCIM/Protegida, aberta e visível na Galeria),
    // pergunta se leva de volta. Devolve true se mostrou a pergunta.
    private fun oferecerVoltaAoCofre(): Boolean {
        if (perguntouFora) return false
        val fora = try { Ferramentas.pastasForaDoCofre() } catch (_: Exception) { emptyList() }
        if (fora.isEmpty()) return false
        perguntouFora = true
        val total = fora.sumOf { it.second }
        val nomes = fora.joinToString("\n") { "• DCIM/${it.first.name} (${it.second})" }
        AlertDialog.Builder(this)
            .setTitle("🔒 Pasta do cofre fora do cofre")
            .setMessage("Achei $total foto(s)/vídeo(s) do cofre fora dele, sem criptografia e aparecendo na Galeria:\n\n$nomes\n\nLevar de volta para o cofre agora? As subpastas voltam como pastas do cofre e tudo é criptografado de novo.")
            .setPositiveButton("Levar para o cofre") { _, _ -> voltarPastasAoCofre(fora.map { it.first }) }
            .setNegativeButton("Agora não") { _, _ -> protegerWhatsApp() }
            .setCancelable(false)
            .show()
        return true
    }

    // Toda vez que o app abre, fotos e vídeos do WhatsApp vão direto para a pasta protegida
    private fun protegerWhatsApp() {
        verificandoWhats = true
        Thread {
            // Cofre único: pastas ocultas antigas viram subpastas do cofre (criptografadas logo abaixo)
            val juntadas = try { Ferramentas.juntarNoCofre() } catch (_: Exception) { 0 }
            if (juntadas > 0) runOnUiThread { info.text = "Passando $juntadas pasta(s) oculta(s) para o cofre e criptografando..." }
            // Garante que nada fica sem criptografia: DCIM/nudes antiga e fotos soltas dentro da Protegida
            val recolhidas = try { Ferramentas.recolherNudesAntiga() } catch (_: Exception) { emptyList() }
            if (recolhidas.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, recolhidas.toTypedArray(), null, null)
            try { Ferramentas.trancarPendentes() } catch (_: Exception) { }
            try { Ferramentas.soltosParaRecentes() } catch (_: Exception) { }
            // Fotos recebidas no WhatsApp que parecem nudes vão sozinhas para Cofre › Recentes.
            // Cada foto é analisada uma vez só (a lista das já vistas fica guardada).
            val vistas = File(filesDir, "whatsapp_vistas.txt")
            val alvo = try {
                val ja = if (vistas.exists()) vistas.readLines().filter { it.isNotBlank() }.toHashSet() else HashSet()
                val novas = Ferramentas.fotosRecebidasWhatsApp().filter { it.absolutePath !in ja }
                val nudes = mutableListOf<Midia>()
                for ((k, f) in novas.withIndex()) {
                    if (k % 20 == 0) runOnUiThread { info.text = "Procurando nudes no WhatsApp: $k de ${novas.size}" }
                    val nude = try { Ferramentas.pareceNude(f) } catch (_: Exception) { false }
                    if (nude) nudes.add(Midia(f, Ferramentas.dataDe(f))) else ja.add(f.absolutePath)
                }
                if (novas.isNotEmpty()) vistas.writeText(ja.joinToString("\n"))
                nudes
            } catch (_: Exception) { emptyList() }
            val pasta = if (alvo.isNotEmpty()) Ferramentas.pastaRecentes() else null
            runOnUiThread {
                verificandoWhats = false
                if (pasta != null && pastaAberta == null && !ServicoOrganizar.rodando && esperando < 0) {
                    automatico = true
                    iniciarServico("pasta", alvo, pasta)
                } else if (!jaProcurou) procurar()
            }
        }.start()
    }

    // Ao sair do app o cofre continua aberto; fecha sozinho após 5 min sem uso
    override fun onStop() {
        super.onStop()
        visivel = false
        handler.removeCallbacks(abrirCofre)
        // Ao fechar, apaga as pastas vazias do DCIM (se nada estiver sendo movido)
        if (!ServicoOrganizar.rodando && esperando < 0) Thread { try { Ferramentas.apagarPastasVazias() } catch (_: Exception) { } }.start()
        // Ao sair do app: some a cópia usada para encaminhar (menos durante o encaminhar) e as cópias abertas do cofre
        if (!compartilhando) File(cacheDir, "compartilhar").deleteRecursively()
        if (pastaAberta == null) File(cacheDir, "cofre").deleteRecursively()
    }

    private fun trancarCofre() {
        File(cacheDir, "cofre").deleteRecursively()
        if (pastaAberta != null) {
            try { visualizador?.dismiss() } catch (_: Exception) { }
            videoTocando = null
            pastaAberta = null
            grupos = null
            selecionadas.clear()
            pastasSel.clear()
            todas = guardadas ?: emptyList()
            jaProcurou = false
            aplicarFiltros()
            if (visivel) Toast.makeText(this, "Cofre fechado (5 min sem uso).", Toast.LENGTH_LONG).show()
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
        if (::lista.isInitialized) {
            pinca.onTouchEvent(e)
            // Com dois dedos é pinça: a lista não rola nem seleciona foto
            if (e.pointerCount > 1) {
                puxando = false
                handler.removeCallbacks(abrirCofre)
                if (!cancelouToque) {
                    cancelouToque = true
                    val c = MotionEvent.obtain(e)
                    c.action = MotionEvent.ACTION_CANCEL
                    super.dispatchTouchEvent(c)
                    c.recycle()
                }
                return true
            }
            if (e.actionMasked == MotionEvent.ACTION_DOWN) cancelouToque = false
            if (cancelouToque) return true
            gesto(e)
        }
        return super.dispatchTouchEvent(e)
    }

    private val pinca by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean { fatorPinca = 1f; return true }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                fatorPinca *= d.scaleFactor
                if (fatorPinca < 0.7f) { mudarNivel(1); fatorPinca = 1f }
                else if (fatorPinca > 1.4f) { mudarNivel(-1); fatorPinca = 1f }
                return true
            }
        })
    }

    // Fechar os dedos: miniaturas menores e agrupa por mês, ano ou tudo junto
    private fun mudarNivel(d: Int) {
        val n = (nivel + d).coerceIn(0, NIVEIS.size - 1)
        if (n == nivel) return
        val topo = linhas.getOrNull(lista.firstVisiblePosition)
        val ref = (topo as? Linha)?.itens?.firstOrNull() ?: (topo as? Cabecalho)?.itens?.firstOrNull()
        nivel = n
        prefs().edit().putInt("nivel", n).apply()
        colunas = NIVEIS[n]
        lado = (resources.displayMetrics.widthPixels - 32) / colunas
        lista.adapter = adaptador
        montarLinhas()
        val i = linhas.indexOfFirst { it is Linha && ref != null && ref in it.itens }
        if (i >= 0) lista.setSelection(if (i > 0 && linhas[i - 1] is Cabecalho) i - 1 else i)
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
        if (procurando || ServicoOrganizar.rodando || esperando >= 0) return
        if (!temAcesso()) { pedirAcesso(); return }
        procurando = true
        jaProcurou = true
        val base = pastaAberta
        info.text = "Procurando arquivos..."
        Thread { try {
            if (base == null) try { Ferramentas.limparStatus() } catch (_: Exception) { }
            val arquivos = mutableListOf<File>()
            // No cofre mostra só as fotos da pasta aberta (as subpastas aparecem como linhas de pasta)
            if (base != null && Ferramentas.dentroEspecial(base))
                base.listFiles()?.filter { it.isFile && (Ferramentas.criptografado(it) || Ferramentas.ehMidia(it)) }?.let { arquivos.addAll(it) }
            else if (base != null) Ferramentas.coletar(base, arquivos) else Ferramentas.raizes().forEach { Ferramentas.coletar(it, arquivos) }
            // As datas já lidas ficam guardadas; só as fotos novas precisam ser abertas
            val salvas = if (base == null) Ferramentas.lerDatas(arquivoDatas()) else HashMap()
            val res = Ferramentas.comDatas(arquivos, salvas) { k, total -> runOnUiThread { info.text = "Lendo datas das novas: $k de $total" } }
            if (base == null) Ferramentas.salvarDatas(arquivoDatas(), res)
            val pastas = if (base != null && Ferramentas.dentroEspecial(base)) Ferramentas.pastasDoCofre(base) else emptyList()
            runOnUiThread {
                procurando = false
                if (base?.absolutePath == pastaAberta?.absolutePath) {
                    pastasDoCofre = pastas
                    todas = res
                    if (base == null) guardadas = res
                    aplicarFiltros()
                } else procurar()
            }
        } catch (e: Throwable) {
            // Se algo der errado, a busca não pode ficar travada (senão Repetidas e Procurar param de funcionar)
            runOnUiThread { procurando = false; info.text = "Erro ao procurar as fotos: ${e.message ?: e.javaClass.simpleName}" }
        } }.start()
    }

    // Repetidas não roda junto com a busca de fotos: avisa em vez de ignorar o toque
    private fun ocupado(): Boolean {
        if (!procurando) return false
        aviso("Espere a busca de fotos terminar e tente de novo.")
        return true
    }

    private fun erroRepetidas(e: Throwable) = runOnUiThread {
        procurando = false
        atualizarLista()
        aviso("Não consegui procurar as repetidas: ${e.message ?: e.javaClass.simpleName}")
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
            linhasDePasta()
            if (nivel == NIVEIS.size - 1) filtradas.chunked(colunas).forEach { linhas.add(Linha(it)) }
            else filtradas.groupBy { Ferramentas.dia(it.data).take(if (nivel == 0) 10 else if (nivel == 1) 7 else 4) }.forEach { (k, itens) ->
                val t = "${tituloGrupo(k)} — ${itens.size} " + (if (itens.size == 1) "item" else "itens")
                linhas.add(Cabecalho(t, itens))
                itens.chunked(colunas).forEach { linhas.add(Linha(it)) }
            }
            visiveis = filtradas
        }
        atualizarLista()
    }

    private fun atualizarLista() {
        val verdes = todas.count { it.migrada }
        info.text = (if (pastaAberta != null) "Total: ${todas.size}\n" else "Total: ${todas.size} | Verdes: $verdes | Vermelhas: ${todas.size - verdes}\n") +
            "Mostrando: ${visiveis.size} | Selecionadas: ${selecionadas.size}" +
            (if (pastasSel.isNotEmpty()) " | Pastas selecionadas: ${pastasSel.size}" else "")
        val g = grupos
        val pa = pastaAberta
        when {
            g != null -> { faixa.visibility = View.VISIBLE; faixaTexto.text = "Repetidas ($tipoRepetidas): ${g.size} grupo(s)" }
            pa != null -> { faixa.visibility = View.VISIBLE; faixaTexto.text = "🔒 Cofre" + pa.absolutePath.removePrefix(File(Ferramentas.cofre, Ferramentas.ESPECIAL).absolutePath).replace("/", " › ") }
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
            pastasSel.clear()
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

    // "2026-10-27" vira 27/10/2026; "2026-10" vira Outubro 2026; "2026" fica igual
    private fun tituloGrupo(k: String): String {
        val p = k.split("-")
        return when (p.size) {
            3 -> formatarDia(k)
            2 -> (p[1].toIntOrNull()?.let { meses.getOrNull(it - 1) } ?: p[1]) + " " + p[0]
            else -> k
        }
    }

    private fun formatarDia(d: String): String {
        val p = d.split("-")
        return if (p.size == 3) "${p[2]}/${p[1]}/${p[0]}" else d
    }

    private fun relativo(p: File): String = p.absolutePath.removePrefix(Ferramentas.raiz.absolutePath).ifEmpty { "/" }

    // ---------- Grade de fotos ----------
    // ---------- Pastas dentro do cofre ----------
    private fun cofreRaiz() = File(Ferramentas.cofre, Ferramentas.ESPECIAL)

    private fun linhasDePasta() {
        val pa = pastaAberta ?: return
        if (!Ferramentas.dentroEspecial(pa)) return
        if (!Ferramentas.ehEspecial(pa)) linhas.add(PastaLinha("⬆  Voltar") { subirPasta() })
        pastasDoCofre.chunked(3).forEach { linhas.add(PastasLinha(it)) }
    }

    private fun abrirCofreRaiz() {
        val cofre = Ferramentas.pastaEspecial()
        if (cofre == null) aviso("Não consegui preparar o cofre.") else abrirEspecial(cofre)
    }

    // Uma linha com até 3 pastas: miniatura (foto mais recente) e nome
    private fun novaLinhaPastas(): LinearLayout {
        val l = LinearLayout(this)
        val t = (resources.displayMetrics.widthPixels - 32) / 3
        repeat(3) {
            val cel = LinearLayout(this)
            cel.orientation = LinearLayout.VERTICAL
            cel.setPadding(6, 6, 6, 12)
            val img = ImageView(this)
            img.scaleType = ImageView.ScaleType.CENTER_CROP
            cel.addView(img, LinearLayout.LayoutParams(MATCH, t - 12))
            cel.addView(TextView(this).apply { textSize = 14f; maxLines = 2; setPadding(0, 6, 0, 0) })
            l.addView(cel, LinearLayout.LayoutParams(t, WRAP))
        }
        return l
    }

    private fun preencherPasta(cel: LinearLayout, p: PastaCofre?) {
        if (p == null) { cel.visibility = View.INVISIBLE; cel.setOnClickListener(null); cel.setOnLongClickListener(null); return }
        cel.visibility = View.VISIBLE
        val img = cel.getChildAt(0) as ImageView
        (cel.getChildAt(1) as TextView).text = "📁 ${p.pasta.name}\n${p.qtd} " + (if (p.qtd == 1) "item" else "itens")
        // Segurando o dedo seleciona; com alguma pasta selecionada, tocar também seleciona
        val c0 = p.pasta.absolutePath
        cel.setBackgroundColor(if (c0 in pastasSel) Color.argb(110, 30, 120, 255) else Color.TRANSPARENT)
        cel.setOnClickListener { if (pastasSel.isNotEmpty()) alternarPasta(p.pasta) else abrirPastaDoCofre(p.pasta) }
        cel.setOnLongClickListener { alternarPasta(p.pasta); true }
        val capa = p.capa
        img.tag = capa?.absolutePath
        if (capa == null) { img.setImageDrawable(null); img.setBackgroundColor(Color.DKGRAY); return }
        val c = capa.absolutePath
        val b = cache.get(c)
        if (b != null) { img.setImageBitmap(b); return }
        img.setImageDrawable(null)
        img.setBackgroundColor(Color.DKGRAY)
        val t = (resources.displayMetrics.widthPixels - 32) / 3
        trabalho.execute {
            if (img.tag != c) return@execute
            val bm = Ferramentas.miniatura(Midia(capa, Date(capa.lastModified())), t)
            if (bm != null) cache.put(c, bm)
            runOnUiThread { if (img.tag == c) img.setImageBitmap(bm) }
        }
    }

    private fun ehRecentes(p: File) = p.absolutePath == File(cofreRaiz(), Ferramentas.RECENTES).absolutePath

    private fun alternarPasta(p: File) {
        if (ehRecentes(p)) { aviso("A pasta Recentes é fixa: não pode ser movida nem excluída."); return }
        if (!pastasSel.remove(p.absolutePath)) pastasSel.add(p.absolutePath)
        atualizarLista()
    }

    private fun abrirPastaDoCofre(p: File) {
        grupos = null
        selecionadas.clear()
        pastasSel.clear()
        todas = emptyList()
        pastasDoCofre = emptyList()
        pastaAberta = p
        aplicarFiltros()
        procurar()
    }

    private fun subirPasta() {
        val pa = pastaAberta ?: return
        if (Ferramentas.dentroEspecial(pa) && !Ferramentas.ehEspecial(pa)) abrirPastaDoCofre(pa.parentFile ?: cofreRaiz())
    }

    // Voltar do celular: dentro de uma pasta do cofre sobe uma pasta; na tela do cofre, fecha o cofre
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val pa = pastaAberta
        if (pa != null && Ferramentas.dentroEspecial(pa) && !Ferramentas.ehEspecial(pa)) subirPasta()
        else if (pa != null) sairModo()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private inner class Adaptador : BaseAdapter() {
        override fun getCount() = linhas.size
        override fun getItem(p: Int): Any = linhas[p]
        override fun getItemId(p: Int) = p.toLong()
        override fun getViewTypeCount() = 4
        override fun getItemViewType(p: Int) = when (linhas[p]) { is Cabecalho -> 0; is PastaLinha -> 2; is PastasLinha -> 3; else -> 1 }

        override fun getView(p: Int, convertView: View?, parent: ViewGroup?): View {
            val item = linhas[p]
            if (item is PastasLinha) {
                val v = (convertView as? LinearLayout) ?: novaLinhaPastas()
                for (i in 0 until 3) preencherPasta(v.getChildAt(i) as LinearLayout, item.pastas.getOrNull(i))
                return v
            }
            if (item is PastaLinha) {
                val v = (convertView as? TextView) ?: TextView(this@MainActivity).apply { textSize = 17f; setPadding(16, 26, 16, 26) }
                v.text = item.texto
                v.setOnClickListener { item.acao() }
                return v
            }
            if (item is Cabecalho) {
                val v = (convertView as? LinearLayout) ?: novoCabecalho()
                v.getChildAt(0).setBackgroundColor(if (pastaAberta != null) Color.TRANSPARENT else if (item.tudoVerde) VERDE else VERMELHO)
                (v.getChildAt(1) as TextView).text = item.titulo
                val sel = v.getChildAt(2) as TextView
                val caminhos = item.itens.map { it.arquivo.absolutePath }
                val marcadas = caminhos.count { it in selecionadas }
                val todosSel = marcadas == caminhos.size
                sel.text = if (todosSel) "●" else if (marcadas > 0) "◐" else "○"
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
        l.addView(TextView(this).apply { textSize = 24f; setTextColor(AZUL); setPadding(30, 0, 16, 0) })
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
            play.textSize = if (colunas <= 4) 28f else 16f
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
        // Dentro da pasta oculta não tem marca de cor
        cel.getChildAt(1).visibility = if (pastaAberta != null) View.GONE else View.VISIBLE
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
    // ---------- Visualizar (tela cheia, arrastar para o lado) ----------
    // Área da foto: arrastar para o lado troca de foto; um toque mostra ou esconde os botões
    private inner class AreaArrastar : FrameLayout(this@MainActivity) {
        var aoArrastar: (Int) -> Unit = {}
        var aoTocar: () -> Unit = {}
        private var x0 = 0f
        private var y0 = 0f
        private var t0 = 0L

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            super.dispatchTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { x0 = e.x; y0 = e.y; t0 = e.eventTime }
                MotionEvent.ACTION_UP -> {
                    val dx = e.x - x0
                    val dy = e.y - y0
                    val limite = resources.displayMetrics.density * 60
                    if (abs(dx) > limite && abs(dx) > abs(dy) * 1.5f) { val lado = if (dx < 0) 1 else -1; post { aoArrastar(lado) } }
                    else if (abs(dx) < limite / 4 && abs(dy) < limite / 4 && e.eventTime - t0 < 300) post { aoTocar() }
                }
            }
            // Fica com o toque até o fim, mesmo que a foto não use, para perceber o arrastar
            return true
        }
    }

    private fun abrir(lista: List<Midia>, inicio: Int, naLixeira: Boolean = false) {
        if (lista.isEmpty()) return
        val itens = lista.toMutableList()
        var pos = inicio.coerceIn(0, itens.size - 1)
        var video: VideoView? = null
        val d = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        visualizador = d
        videoTocando = { video?.isPlaying == true }
        val tela = object : FrameLayout(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                ultimoMovimento = System.currentTimeMillis()
                return super.dispatchTouchEvent(ev)
            }
        }
        tela.setBackgroundColor(Color.BLACK)
        val area = AreaArrastar()
        tela.addView(area, FrameLayout.LayoutParams(MATCH, MATCH))
        val fundo = Color.argb(140, 0, 0, 0)

        // Barra de cima: fechar, contador e menu ⋮
        val topo = LinearLayout(this)
        topo.setGravity(Gravity.CENTER_VERTICAL)
        topo.setBackgroundColor(fundo)
        topo.setPadding(10, 30, 10, 0)
        val contador = TextView(this)
        contador.setTextColor(Color.WHITE)
        contador.textSize = 15f
        contador.setPadding(20, 0, 20, 0)
        val barraBaixo = LinearLayout(this)
        barraBaixo.setBackgroundColor(fundo)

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
                v.setOnPreparedListener { v.start() }
                area.addView(v, FrameLayout.LayoutParams(MATCH, MATCH, Gravity.CENTER))
                video = v
                if (Ferramentas.criptografado(m.arquivo)) {
                    // Vídeo do cofre: cópia aberta temporária, apagada ao sair do app
                    Thread {
                        val tmp = File(File(cacheDir, "cofre"), m.arquivo.relativeTo(Ferramentas.cofre).path.removeSuffix("." + Ferramentas.EXT))
                        val ok = try { if (!tmp.exists()) Ferramentas.descriptografar(m.arquivo, tmp); true } catch (_: Exception) { tmp.delete(); false }
                        runOnUiThread { if (ok && itens.getOrNull(pos) === m && video === v) v.setVideoPath(tmp.absolutePath) }
                    }.start()
                } else v.setVideoPath(m.arquivo.absolutePath)
            } else {
                val iv = ImageView(this)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                area.addView(iv, FrameLayout.LayoutParams(MATCH, MATCH))
                val tam = resources.displayMetrics.widthPixels
                Thread {
                    val b = try {
                        if (Ferramentas.criptografado(m.arquivo)) Ferramentas.imagemCifrada(m.arquivo, tam)
                        else Ferramentas.carregarImagem(m.arquivo, tam)
                    } catch (_: Exception) { null }
                    runOnUiThread { if (itens.getOrNull(pos) === m) iv.setImageBitmap(b) }
                }.start()
            }
        }

        fun passar(lado: Int) {
            val n = pos + lado
            if (n in itens.indices) { pos = n; mostrar() }
        }

        fun excluirAtual() {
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

        fun detalhes() {
            val m = itens[pos]
            Thread {
                val s = Ferramentas.informacoes(m, !oculto(m.arquivo))
                runOnUiThread { aviso(s) }
            }.start()
        }

        fun botao(t: String, acao: () -> Unit) = Button(this).apply {
            text = t; isAllCaps = false; textSize = 20f
            setBackgroundColor(Color.TRANSPARENT); setTextColor(Color.WHITE)
            setOnClickListener { acao() }
        }

        topo.addView(botao("✖") { d.dismiss() })
        topo.addView(contador, LinearLayout.LayoutParams(0, WRAP, 1f))
        val mais = botao("⋮") { }
        mais.setOnClickListener {
            val opcoes = mutableListOf<Pair<String, () -> Unit>>("ℹ️  Detalhes" to { detalhes() })
            if (!naLixeira) {
                opcoes.add("📤  Encaminhar" to { encaminhar(listOf(itens[pos])) })
                opcoes.add("🗑️  Excluir" to { excluirAtual() })
                if (Ferramentas.criptografado(itens[pos].arquivo)) opcoes.add("🔓  Devolver p/ galeria" to {
                    val m = itens[pos]
                    devolverParaGaleria(listOf(m)) {
                        video?.stopPlayback()
                        video = null
                        itens.remove(m)
                        if (itens.isEmpty()) d.dismiss()
                        else {
                            if (pos >= itens.size) pos = itens.size - 1
                            mostrar()
                        }
                    }
                })
            }
            val pm = PopupMenu(this, mais)
            opcoes.forEachIndexed { i, o -> pm.menu.add(0, i, i, o.first) }
            pm.setOnMenuItemClickListener { opcoes[it.itemId].second(); true }
            pm.show()
        }
        topo.addView(mais)
        tela.addView(topo, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP))

        // Barra de baixo: setinhas e os botões mais usados
        fun botaoBaixo(t: String, acao: () -> Unit) = barraBaixo.addView(botao(t, acao), LinearLayout.LayoutParams(0, WRAP, 1f))
        botaoBaixo("◀") { passar(-1) }
        if (!naLixeira) {
            botaoBaixo("📤") { encaminhar(listOf(itens[pos])) }
            botaoBaixo("🗑️") { excluirAtual() }
        }
        botaoBaixo("▶") { passar(1) }
        tela.addView(barraBaixo, FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM))

        area.aoArrastar = { passar(it) }
        area.aoTocar = {
            val v = if (topo.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            topo.visibility = v
            barraBaixo.visibility = v
        }
        d.setOnDismissListener { video?.stopPlayback(); if (visualizador === d) { visualizador = null; videoTocando = null } }
        mostrar()
        d.setContentView(tela)
        @Suppress("DEPRECATION")
        d.window?.decorView?.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        d.show()
    }

    // ---------- Encaminhar ----------
    private fun encaminharSelecionadas() {
        if (selecionadas.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto)."); return }
        encaminhar(todas.filter { it.arquivo.absolutePath in selecionadas })
    }

    // Itens das pastas ocultas (ou da cópia aberta da pasta protegida)
    private fun oculto(f: File): Boolean {
        val c = f.absolutePath
        return c.startsWith(Ferramentas.cofre.absolutePath + "/") || c.startsWith(cacheDir.absolutePath + "/")
    }

    // A Galeria não enxerga as pastas ocultas, então o app entrega o arquivo direto para o outro app
    private fun uriOculto(f: File): Uri? = try {
        val arq = if (f.absolutePath.startsWith(cacheDir.absolutePath + "/")) {
            // A cópia aberta da pasta protegida some ao sair do app; usa uma cópia própria para encaminhar
            val c = File(File(cacheDir, "compartilhar"), f.name)
            c.parentFile?.mkdirs()
            f.copyTo(c, overwrite = true)
        } else f
        FileProvider.getUriForFile(this, "$packageName.arquivos", arq)
    } catch (_: Exception) { null }

    private fun encaminhar(itens: List<Midia>) {
        if (itens.isEmpty()) return
        val (cofre, resto) = itens.partition { Ferramentas.criptografado(it.arquivo) }
        val (ocultos, normais) = resto.partition { oculto(it.arquivo) }
        val mimes = itens.map { Ferramentas.mimeDe(Ferramentas.nomeReal(it.arquivo)) }
        avisarVisuUnica = cofre.isNotEmpty() || ocultos.isNotEmpty()
        // Do cofre: descriptografa antes, com barra de progresso; a lista de apps só abre no fim
        prepararDoCofre(cofre) { urisCofre ->
            Thread {
                val urisOcultos = ocultos.mapNotNull { uriOculto(it.arquivo) }
                runOnUiThread {
                    if (normais.isEmpty()) { compartilhar(urisCofre + urisOcultos, mimes); return@runOnUiThread }
                    val uris = ConcurrentHashMap<String, Uri>()
                    val faltam = AtomicInteger(normais.size)
                    val caminhos = normais.map { it.arquivo.absolutePath }.toTypedArray()
                    MediaScannerConnection.scanFile(this, caminhos, null) { path, uri ->
                        if (uri != null) uris[path] = uri
                        if (faltam.decrementAndGet() == 0) runOnUiThread { compartilhar(caminhos.mapNotNull { uris[it] } + urisCofre + urisOcultos, mimes) }
                    }
                }
            }.start()
        }
    }

    // Descriptografa os itens do cofre para cópias temporárias em cache/compartilhar (nome com a extensão
    // certa, em minúsculas), mostrando a porcentagem. Cancelar apaga o que já foi feito.
    private fun prepararDoCofre(itens: List<Midia>, depois: (List<Uri>) -> Unit) {
        if (itens.isEmpty()) { depois(emptyList()); return }
        val pasta = File(cacheDir, "compartilhar")
        val barra = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val texto = TextView(this).apply { text = "0%"; textSize = 16f; setGravity(Gravity.CENTER); setPadding(0, 10, 0, 0) }
        val cancelado = AtomicBoolean(false)
        val janela = AlertDialog.Builder(this)
            .setTitle("Preparando ${itens.size} item(ns) para encaminhar...")
            .setView(caixa(barra, texto))
            .setCancelable(false)
            .setNegativeButton("Cancelar") { _, _ -> cancelado.set(true) }
            .show()
        Thread {
            val total = itens.sumOf { maxOf(1L, it.arquivo.length() - 16) }
            var antes = 0L
            var ultimo = -1
            val uris = mutableListOf<Uri>()
            val feitos = mutableListOf<File>()
            var erro: String? = null
            try {
                for (m in itens) {
                    val real = File(Ferramentas.nomeReal(m.arquivo))
                    val ext = real.extension.lowercase()
                    var dest = File(pasta, "${real.nameWithoutExtension}.$ext")
                    var n = 1
                    while (dest.exists()) { dest = File(pasta, "${real.nameWithoutExtension}_$n.$ext"); n++ }
                    feitos.add(dest)
                    Ferramentas.descriptografarRapido(m.arquivo, dest) { b ->
                        val pct = ((antes + b) * 100 / total).toInt().coerceIn(0, 100)
                        if (pct != ultimo) { ultimo = pct; runOnUiThread { barra.progress = pct; texto.text = "$pct%" } }
                        !cancelado.get()
                    }
                    antes += maxOf(1L, m.arquivo.length() - 16)
                    uris.add(FileProvider.getUriForFile(this, "$packageName.arquivos", dest))
                }
            } catch (_: InterruptedException) {
            } catch (e: Exception) { erro = e.message ?: e.javaClass.simpleName }
            if (cancelado.get() || erro != null) feitos.forEach { it.delete() }
            runOnUiThread {
                try { janela.dismiss() } catch (_: Exception) { }
                when {
                    cancelado.get() -> { }
                    // Saiu do app no meio: não abre a lista de apps sozinho e apaga as cópias
                    !visivel -> feitos.forEach { it.delete() }
                    erro != null -> aviso("Não consegui preparar para encaminhar: $erro")
                    else -> depois(uris)
                }
            }
        }.start()
    }

    // Manda como foto/vídeo com o tipo certo (image/jpeg, video/mp4...), nunca como documento,
    // para o WhatsApp oferecer a visualização única
    private fun compartilhar(lista: List<Uri>, mimes: List<String>) {
        if (lista.isEmpty()) { aviso("Não consegui preparar para encaminhar."); return }
        val distintos = mimes.distinct()
        val tipo = when {
            distintos.size == 1 -> distintos[0]
            distintos.all { it.startsWith("image/") } -> "image/*"
            distintos.all { it.startsWith("video/") } -> "video/*"
            else -> "*/*"
        }
        val i = if (lista.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, lista[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(lista))
        i.type = tipo
        i.clipData = ClipData(ClipDescription("Fotos", distintos.toTypedArray()), ClipData.Item(lista[0])).apply { lista.drop(1).forEach { addItem(ClipData.Item(it)) } }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val abrirLista = {
            compartilhando = true
            startActivity(Intent.createChooser(i, "Encaminhar para"))
        }
        if (!avisarVisuUnica) abrirLista()
        else AlertDialog.Builder(this)
            .setTitle("Visualização única")
            .setMessage("No WhatsApp, antes de enviar, toque no 1 (ao lado do botão Enviar) para mandar em visualização única.\n\nFunciona com 1 foto ou 1 vídeo por vez.")
            .setPositiveButton("Entendi") { _, _ -> abrirLista() }
            .setNegativeButton("Cancelar") { _, _ -> File(cacheDir, "compartilhar").deleteRecursively() }
            .setCancelable(false)
            .show()
    }

    // ---------- Mover / Renomear ----------
    private fun iniciarServico(acao: String, alvo: List<Midia>, destino: File?) {
        if (ServicoOrganizar.rodando) { aviso("Já tem um processo rodando."); return }
        if (pastaAberta?.let { Ferramentas.dentroEspecial(it) } == true) { aviso("Dentro do cofre dá só pra ver, encaminhar e excluir."); return }
        if (alvo.isEmpty()) { aviso("Nada para fazer."); return }
        ServicoOrganizar.fila = alvo
        ServicoOrganizar.acao = acao
        ServicoOrganizar.destino = destino
        esperando = ServicoOrganizar.rodadas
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
            "🔒  Mandar pro cofre" to { mandarProCofre() },
            "📁  Pastas das fotos → cofre" to { pastasDasFotos() },
            "🔍  Verificar cofre" to { verificarCofre() },
            "📂  Mover para..." to { moverParaPasta() },
            "✏️  Renomear" to { confirmarServico("renomear") },
            "👥  Repetidas" to { menuRepetidas() },
            "♻️  Lixeira" to { abrirLixeira() },
            "🌓  Tema" to { escolherTema() },
            "⬇️  Verificar atualização" to { verificarAtualizacao() },
            "❎  Limpar seleção" to { selecionadas.clear(); atualizarLista() }
        ).let { l -> if (pastaAberta?.let { Ferramentas.dentroEspecial(it) } == true) opcoesDoCofre() else l }
        val p = PopupMenu(this, ancora)
        opcoes.forEachIndexed { i, o -> p.menu.add(0, i, i, o.first) }
        p.setOnMenuItemClickListener { opcoes[it.itemId].second(); true }
        p.show()
    }

    private fun tituloCofre(p: File): String = "“🔒 " + p.absolutePath.removePrefix(Ferramentas.cofre.absolutePath + "/") + "”"


    // Mandar pro cofre: manda as fotos selecionadas (ou, sem seleção, uma pasta inteira).
    // Tudo que entra no cofre é criptografado.
    // Mandar pro cofre: as fotos selecionadas vão para Cofre › Recentes, criptografadas
    private fun mandarProCofre() {
        val alvo = todas.filter { it.arquivo.absolutePath in selecionadas }
        if (alvo.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto)."); return }
        val rec = Ferramentas.pastaRecentes()
        if (rec == null) { aviso("Não consegui preparar o cofre."); return }
        confirmar("Mandar ${alvo.size} item(ns) para o cofre (pasta Recentes), criptografando e renomeando com data + letras?") { iniciarServico("pasta", alvo, rec) }
    }

    // Mostra as pastas onde estão as fotos da tela inicial, para mandar pastas inteiras pro cofre
    private fun pastasDasFotos() {
        if (ocupado()) return
        val raiz = Ferramentas.raiz.absolutePath
        val android = File(Ferramentas.raiz, "Android").absolutePath
        val contagem = HashMap<String, Int>()
        for (m in todas) {
            var p = m.arquivo.parentFile
            while (p != null && p.absolutePath.startsWith("$raiz/")) {
                val c = p.absolutePath
                if (c != Ferramentas.dcim.absolutePath && c != android && !c.startsWith("$android/")) contagem[c] = (contagem[c] ?: 0) + 1
                p = p.parentFile
            }
        }
        val lista = contagem.keys.sortedBy { it.lowercase() }
        if (lista.isEmpty()) { aviso("Nenhuma pasta com fotos encontrada."); return }
        val nomes = lista.map { c ->
            "📁 " + c.removePrefix("$raiz/") + " (${contagem[c]})" + (if (Ferramentas.saiuDoCofre(File(c))) "  ⚠️ saiu do cofre" else "")
        }.toTypedArray()
        val marcadas = BooleanArray(lista.size)
        AlertDialog.Builder(this)
            .setTitle("Marque as pastas para mandar pro cofre")
            .setMultiChoiceItems(nomes, marcadas) { _, i, v -> marcadas[i] = v }
            .setPositiveButton("🔒 Mandar pro cofre") { _, _ ->
                val esc = lista.filterIndexed { i, _ -> marcadas[i] }.map { File(it) }
                // Se marcou uma pasta e também uma subpasta dela, basta a de cima
                val topo = esc.filter { e -> esc.none { o -> o != e && e.absolutePath.startsWith(o.absolutePath + "/") } }
                if (topo.isEmpty()) { aviso("Nenhuma pasta marcada."); return@setPositiveButton }
                val total = topo.sumOf { contagem[it.absolutePath] ?: 0 }
                confirmar("Mandar ${topo.size} pasta(s) com $total foto(s)/vídeo(s) pro cofre? Elas viram pastas do cofre, são criptografadas e somem da Galeria deste celular.") {
                    voltarPastasAoCofre(topo)
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun voltarPastasAoCofre(pastas: List<File>) {
        if (ServicoOrganizar.rodando || esperando >= 0) { aviso("Já tem um processo rodando."); return }
        info.text = "Levando ${pastas.size} pasta(s) para o cofre..."
        Thread {
            val antigos = mutableListOf<String>()
            var falhas = 0
            for (p in pastas) {
                val r = try { Ferramentas.voltarAoCofre(p) } catch (_: Exception) { null }
                if (r == null) falhas++ else antigos.addAll(r)
            }
            runOnUiThread { info.text = "Criptografando ${antigos.size} foto(s)/vídeo(s)... (pode demorar)" }
            val protegidos = try { Ferramentas.trancarPendentes() } catch (_: Exception) { 0 }
            if (antigos.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, antigos.toTypedArray(), null, null)
            runOnUiThread {
                jaProcurou = false
                procurar()
                aviso("No cofre: ${pastas.size - falhas} pasta(s), $protegidos item(ns) criptografado(s)." +
                    (if (falhas > 0) "\nNão consegui mover $falhas pasta(s)." else "") +
                    "\n\nCópias que o Google Fotos já tinha salvo na nuvem continuam lá.")
            }
        }.start()
    }

    private fun mandarPastaProCofre(cofre: File) {
        escolherPasta("Mandar esta", Ferramentas.raiz) { origem ->
            val c = origem.absolutePath
            if (c == Ferramentas.raiz.absolutePath || c == Ferramentas.dcim.absolutePath ||
                c.startsWith(File(Ferramentas.raiz, "Android").absolutePath)) {
                aviso("Essa pasta não pode ser movida.")
            } else confirmar("Mandar a pasta “${origem.name}” e tudo que tem dentro para o cofre? Ela vira uma pasta do cofre, tudo é criptografado e some da Galeria deste celular.\n\nCópias que o Google Fotos já tinha salvo na nuvem continuam lá: apague pelo Google Fotos se quiser.") {
                moverPasta(origem, cofre)
            }
        }
    }

    private fun moverPasta(origem: File, destino: File) {
        if (ServicoOrganizar.rodando || esperando >= 0) { aviso("Já tem um processo rodando."); return }
        info.text = "Movendo a pasta “${origem.name}”..."
        Thread {
            val r = try { Ferramentas.moverPastaPara(origem, destino) } catch (_: Exception) { null }
            // Na pasta Protegida, tudo que entra é criptografado
            var protegidos = 0
            if (r != null && Ferramentas.dentroEspecial(destino)) {
                runOnUiThread { info.text = "Protegendo as fotos da pasta “${origem.name}”..." }
                protegidos = try { Ferramentas.trancarPendentes() } catch (_: Exception) { 0 }
            }
            if (r != null && r.second.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, r.second.toTypedArray(), null, null)
            runOnUiThread {
                if (r == null) aviso("Não consegui mover a pasta.")
                else {
                    aviso("Pasta movida para ${tituloCofre(r.first)}: ${r.second.size} foto(s)/vídeo(s)" + (if (protegidos > 0) ", criptografados." else "."))
                    jaProcurou = false
                    procurar()
                }
            }
        }.start()
    }

    // topo: até onde dá para voltar (o armazenamento todo, ou uma pasta oculta)
    private fun escolherPasta(botao: String, atual: File, topo: File = Ferramentas.raiz, aoEscolher: (File) -> Unit) {
        val subs = Ferramentas.subpastas(atual)
        val ehRaiz = atual.absolutePath == topo.absolutePath
        val nomes = mutableListOf<String>()
        if (!ehRaiz) nomes.add("⬆ Voltar")
        subs.forEach { nomes.add("📁 " + it.name) }
        val cofre = Ferramentas.cofre.absolutePath
        val titulo = if (atual.absolutePath.startsWith("$cofre/")) "🔒 " + atual.absolutePath.removePrefix("$cofre/") else "📂 " + relativo(atual)
        AlertDialog.Builder(this)
            .setTitle(titulo)
            .setItems(nomes.toTypedArray()) { _, i ->
                if (!ehRaiz && i == 0) escolherPasta(botao, atual.parentFile ?: topo, topo, aoEscolher)
                else escolherPasta(botao, subs[if (ehRaiz) i else i - 1], topo, aoEscolher)
            }
            .setPositiveButton(botao) { _, _ -> aoEscolher(atual) }
            .setNeutralButton("Nova pasta") { _, _ -> novaPasta(atual) { nova -> escolherPasta(botao, nova, topo, aoEscolher) } }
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
        if (ocupado()) return
        procurando = true
        val base = filtradas
        Thread { try {
            val candidatos = base.groupBy { it.arquivo.length() }.values.filter { it.size > 1 }
            val total = candidatos.sumOf { it.size }
            var feitos = 0
            val res = mutableListOf<List<Midia>>()
            for (g in candidatos) {
                val porHash = g.groupBy { m ->
                    feitos++
                    val f = feitos
                    if (f % 10 == 0) runOnUiThread { info.text = "Comparando arquivos: $f de $total" }
                    try { Ferramentas.md5(m.arquivo) } catch (_: Throwable) { m.arquivo.absolutePath }
                }
                res.addAll(porHash.values.filter { it.size > 1 })
            }
            runOnUiThread { procurando = false; mostrarRepetidas(res, "idênticas") }
        } catch (e: Throwable) { erroRepetidas(e) } }.start()
    }

    private fun buscarParecidas() {
        if (ocupado()) return
        procurando = true
        val base = filtradas
        Thread { try {
            val fotos = base.filter { !it.video }
            val hashes = ArrayList<Pair<Midia, Long>>()
            for ((k, m) in fotos.withIndex()) {
                if (k % 10 == 0) runOnUiThread { info.text = "Analisando fotos: $k de ${fotos.size}" }
                try { Ferramentas.dHash(m.arquivo)?.let { hashes.add(m to it) } } catch (_: Throwable) { }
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
        } catch (e: Throwable) { erroRepetidas(e) } }.start()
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
        if (pastasSel.isNotEmpty()) { excluirPastasDoCofre(pastasSel.map { File(it) }.filter { it.exists() }); return }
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
                try { if (Ferramentas.paraLixeira(m.arquivo)) feitos.add(c) else falhas++ } catch (_: Exception) { falhas++ }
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

    // Tira as fotos do cofre: saem descriptografadas para o DCIM, na pasta da data delas
    private fun devolverParaGaleria(alvo: List<Midia>, depois: () -> Unit = {}) {
        val itens = alvo.filter { Ferramentas.criptografado(it.arquivo) }
        if (itens.isEmpty()) { aviso("Selecione fotos do cofre primeiro (segure o dedo numa foto)."); return }
        confirmar("Devolver ${itens.size} item(ns) para a galeria? Saem do cofre descriptografados e voltam para o DCIM, na pasta da data.") {
            info.text = "Devolvendo ${itens.size} item(ns) para a galeria..."
            Thread {
                val feitos = mutableSetOf<String>()
                val novos = mutableListOf<String>()
                var falhas = 0
                for (m in itens) {
                    val dest = try { Ferramentas.devolver(m.arquivo, m.data) } catch (_: Exception) { null }
                    if (dest != null) { feitos.add(m.arquivo.absolutePath); novos.add(dest.absolutePath) } else falhas++
                }
                if (novos.isNotEmpty()) MediaScannerConnection.scanFile(this@MainActivity, novos.toTypedArray(), null, null)
                runOnUiThread {
                    todas = todas.filter { it.arquivo.absolutePath !in feitos }
                    selecionadas.removeAll(feitos)
                    aplicarFiltros()
                    if (feitos.isNotEmpty()) depois()
                    aviso("Devolvidos para a galeria: ${feitos.size}" + (if (falhas > 0) "\nNão consegui: $falhas" else ""))
                }
            }.start()
        }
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
        val uri = FileProvider.getUriForFile(this, "com.marcelo.organizarfotos.arquivos", apk)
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

    // Painel do gesto secreto: agora é só o cofre
    // Menu ⋮ dentro do cofre
    private fun opcoesDoCofre(): List<Pair<String, () -> Unit>> {
        val sel = { todas.filter { it.arquivo.absolutePath in selecionadas } }
        val pa = pastaAberta
        // Dentro de uma pasta (que não seja a tela principal do cofre nem a Recentes): mover a própria pasta
        val podeMoverPasta = pa != null && !Ferramentas.ehEspecial(pa) && pa.absolutePath != File(cofreRaiz(), Ferramentas.RECENTES).absolutePath
        val selPastas = pastasSel.map { File(it) }.filter { it.exists() }
        val umaComSubs = (selPastas.singleOrNull() ?: if (selPastas.isEmpty() && podeMoverPasta) pa else null)
            ?.takeIf { Ferramentas.subpastas(it).isNotEmpty() }
        val dePastas = mutableListOf<Pair<String, () -> Unit>>()
        if (selPastas.isNotEmpty()) {
            dePastas.add("📁  Mover pastas selecionadas (${selPastas.size})" to { moverPastasDoCofre(selPastas) })
            dePastas.add("🗑️  Excluir pastas selecionadas (${selPastas.size})" to { excluirPastasDoCofre(selPastas) })
        } else if (podeMoverPasta) {
            dePastas.add("📁  Mover esta pasta" to { moverPastaDoCofre(pa!!) })
            dePastas.add("🗑️  Excluir esta pasta" to { excluirPastasDoCofre(listOf(pa!!)) })
        }
        if (umaComSubs != null) dePastas.add("⬆  Tirar as subpastas de “${umaComSubs.name}”" to { tirarSubpastas(umaComSubs, Ferramentas.subpastas(umaComSubs)) })
        return listOf<Pair<String, () -> Unit>>("🔍  Verificar cofre" to { verificarCofre() }) + dePastas + listOf(
            "📤  Encaminhar" to { encaminharSelecionadas() },
            "📁  Mover para pasta" to { moverNoCofre(sel()) },
            "🔓  Devolver p/ galeria" to { devolverParaGaleria(sel()) },
            "➕  Nova pasta" to { pastaAberta?.let { pa -> novaPasta(pa) { procurar() } } },
            "📥  Mandar uma pasta pro cofre" to { Ferramentas.pastaEspecial()?.let { mandarPastaProCofre(it) } },
            "🔑  Trocar senha" to { criarPin { aviso("Senha trocada.") } },
            "⚠️  Tirar TUDO do cofre (sem criptografia)" to { devolverTudo() },
            "❎  Limpar seleção" to { selecionadas.clear(); pastasSel.clear(); atualizarLista() }
        )
    }

    // Muda as fotos selecionadas de pasta dentro do cofre (continuam criptografadas)
    private fun moverNoCofre(alvo: List<Midia>) {
        val itens = alvo.filter { Ferramentas.criptografado(it.arquivo) }
        if (itens.isEmpty()) { aviso("Selecione as fotos primeiro (segure o dedo numa foto).\n\nPara mover pastas, segure o dedo nelas e use ⋮ → Mover pastas selecionadas."); return }
        escolherPastaDoCofre { destino ->
            confirmar("Mover ${itens.size} item(ns) para ${tituloCofre(destino)}?") {
                Thread {
                    var falhas = 0
                    for (m in itens) if (!(try { Ferramentas.moverNoCofre(m.arquivo, destino) } catch (_: Exception) { false })) falhas++
                    runOnUiThread {
                        selecionadas.clear()
                        procurar()
                        aviso("Movidos: ${itens.size - falhas}" + (if (falhas > 0) "\nNão consegui: $falhas" else ""))
                    }
                }.start()
            }
        }
    }

    // Lista todas as pastas do cofre (Recentes primeiro) e deixa criar uma nova
    // pasta: a pasta sendo movida (ela e as subpastas dela não podem ser destino). Sem ela, são fotos.
    // movidas: as pastas sendo movidas (elas e as subpastas delas não podem ser destino). Vazio: são fotos.
    private fun escolherPastaDoCofre(movidas: List<File> = emptyList(), aoEscolher: (File) -> Unit) {
        val raiz = cofreRaiz()
        val fora = movidas.map { it.absolutePath }.toSet()
        val pastas = raiz.walkTopDown().filter { d ->
            d.isDirectory && d != raiz && !d.name.startsWith(".") &&
                (if (movidas.isEmpty()) d.absolutePath != pastaAberta?.absolutePath
                 else fora.none { d.absolutePath == it || d.absolutePath.startsWith("$it/") })
        }.sortedWith(compareBy({ it.absolutePath != File(raiz, Ferramentas.RECENTES).absolutePath }, { it.relativeTo(raiz).path.lowercase() }))
            .toList()
        // Pastas podem voltar para o nível principal do cofre (se alguma ainda não estiver lá)
        val comRaiz = movidas.any { it.parentFile?.absolutePath != raiz.absolutePath }
        val topo = listOf("➕ Nova pasta") + (if (comRaiz) listOf("🔒 Cofre (nível principal)") else emptyList())
        val nomes = topo + pastas.map { "📁 " + it.relativeTo(raiz).path.replace("/", " › ") }
        AlertDialog.Builder(this)
            .setTitle(when (movidas.size) { 0 -> "Mover para a pasta:"; 1 -> "Mover a pasta “${movidas[0].name}” para:"; else -> "Mover ${movidas.size} pastas para:" })
            .setItems(nomes.toTypedArray()) { _, i ->
                when {
                    i == 0 -> novaPasta(raiz) { aoEscolher(it) }
                    comRaiz && i == 1 -> aoEscolher(raiz)
                    else -> aoEscolher(pastas[i - topo.size])
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // As subpastas saem de dentro da pasta e ficam no nível principal do cofre, junto da Recentes.
    // As fotos soltas da pasta continuam nela.
    private fun tirarSubpastas(pasta: File, subs: List<File>) {
        val raiz = cofreRaiz()
        confirmar("Tirar ${subs.size} subpasta(s) de dentro de “${pasta.name}” e deixar no nível principal do cofre? As fotos soltas de “${pasta.name}” continuam nela.") {
            Thread {
                var falhas = 0
                for (sub in subs) if ((try { Ferramentas.moverPastaNoCofre(sub, raiz) } catch (_: Exception) { null }) == null) falhas++
                runOnUiThread {
                    procurar()
                    aviso("Subpastas no nível principal: ${subs.size - falhas}" + (if (falhas > 0) "\nNão consegui: $falhas" else ""))
                }
            }.start()
        }
    }

    private fun moverPastaDoCofre(pasta: File) = moverPastasDoCofre(listOf(pasta))

    private fun moverPastasDoCofre(pastas: List<File>) {
        if (pastas.any { ehRecentes(it) }) { aviso("A pasta Recentes é fixa e não pode ser movida."); return }
        if (pastas.isEmpty()) return
        escolherPastaDoCofre(pastas) { destino ->
            val para = if (Ferramentas.ehEspecial(destino)) "o nível principal do cofre" else tituloCofre(destino)
            val oque = if (pastas.size == 1) "a pasta “${pastas[0].name}”" else "${pastas.size} pastas"
            confirmar("Mover $oque e tudo que tem dentro para $para?") {
                Thread {
                    val novos = pastas.map { p -> p to (try { Ferramentas.moverPastaNoCofre(p, destino) } catch (_: Exception) { null }) }
                    runOnUiThread {
                        pastasSel.clear()
                        // Se a pasta aberta foi movida, a tela acompanha ela no lugar novo
                        val aberta = novos.firstOrNull { it.first.absolutePath == pastaAberta?.absolutePath }?.second
                        if (aberta != null) abrirPastaDoCofre(aberta) else procurar()
                        val falhas = novos.count { it.second == null }
                        if (falhas > 0) aviso("Não consegui mover $falhas pasta(s).")
                    }
                }.start()
            }
        }
    }

    // Exclui pastas do cofre: as fotos vão para a lixeira do app (criptografadas, dá para restaurar)
    private fun excluirPastasDoCofre(pastas: List<File>) {
        if (pastas.any { ehRecentes(it) }) { aviso("A pasta Recentes é fixa e não pode ser excluída."); return }
        if (pastas.isEmpty()) return
        val qtd = pastas.sumOf { p -> p.walkTopDown().count { it.isFile } }
        val oque = if (pastas.size == 1) "a pasta “${pastas[0].name}”" else "${pastas.size} pastas"
        confirmar("Excluir $oque (com subpastas) e $qtd item(ns)? Os itens vão para a lixeira do app e dá para restaurar de lá.") {
            info.text = "Excluindo..."
            Thread {
                var falhas = 0
                for (p in pastas) falhas += (try { Ferramentas.excluirPastaDoCofre(p) } catch (_: Exception) { null }) ?: 1
                runOnUiThread {
                    pastasSel.clear()
                    // Se a pasta aberta foi excluída, volta para a pasta de cima
                    val pa = pastaAberta
                    if (pa != null && !pa.exists()) abrirPastaDoCofre(generateSequence(pa) { it.parentFile }.firstOrNull { it.exists() } ?: cofreRaiz())
                    else procurar()
                    if (falhas > 0) aviso("Não consegui excluir $falhas item(ns).")
                }
            }.start()
        }
    }

    // Confere se tudo no cofre está criptografado e se a Galeria do celular enxerga algum arquivo de lá
    private fun verificarCofre() {
        info.text = "Verificando o cofre..."
        Thread {
            val protegidos = try { Ferramentas.trancarPendentes() } catch (_: Exception) { 0 }
            val (cripto, abertos) = try { Ferramentas.contarCofre() } catch (_: Exception) { 0 to -1 }
            val naGaleria = try {
                contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns.DATA),
                    MediaStore.MediaColumns.DATA + " LIKE ?", arrayOf(Ferramentas.cofre.absolutePath + "/%"), null)?.use { it.count } ?: 0
            } catch (_: Exception) { -1 }
            runOnUiThread {
                atualizarLista()
                aviso("🔍 Cofre\n\n" +
                    "Criptografados: $cripto\n" +
                    "Abertos (sem criptografia): " + (if (abertos < 0) "não consegui ler" else "$abertos") +
                    (if (protegidos > 0) "\n(acabei de criptografar $protegidos)" else "") + "\n" +
                    "Visíveis na Galeria do celular: " + (if (naGaleria < 0) "não consegui conferir" else "$naGaleria") + "\n\n" +
                    "Se aparecem fotos do cofre em outros aparelhos, são cópias que o Google Fotos já tinha salvo na nuvem antes de irem para o cofre. " +
                    "O app não consegue apagar da nuvem: apague pelo Google Fotos (isso não mexe no cofre).")
            }
        }.start()
    }

    // Tira tudo do cofre (descriptografado): pede a senha de novo antes
    private fun devolverTudo() {
        val cofre = cofreRaiz()
        val original = Ferramentas.pastasOcultas().firstOrNull { Ferramentas.ehEspecial(it.first) }?.second
            ?: File(Ferramentas.dcim, Ferramentas.ESPECIAL).absolutePath
        // Fácil de confundir com "mandar para a pasta principal": pede a senha e a palavra TIRAR
        pedirPin {
            val campo = EditText(this)
            campo.hint = "digite TIRAR"
            campo.setSingleLine(true)
            AlertDialog.Builder(this)
                .setTitle("⚠️ Tirar TUDO do cofre")
                .setMessage("Isto NÃO move pastas dentro do cofre. Todas as fotos SAEM do cofre, DESCRIPTOGRAFADAS, para " +
                    relativo(File(original).parentFile ?: Ferramentas.raiz) + ", e aparecem na Galeria (e o Google Fotos pode enviar para a nuvem).\n\n" +
                    "Para mover pastas dentro do cofre, use Mover esta pasta.\n\nPara continuar, digite TIRAR:")
                .setView(caixa(campo))
                .setPositiveButton("Tirar tudo") { _, _ ->
                    if (campo.text.toString().trim().uppercase() == "TIRAR") desocultar(cofre, original) else aviso("Nada foi feito.")
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
    }

    // Pasta protegida: só lista os arquivos criptografados. As miniaturas são abertas na memória
    // conforme aparecem, e a foto inteira só quando você toca nela.
    private fun abrirEspecial(f: File) {
        info.text = "Abrindo pasta protegida..."
        Thread {
            try { Ferramentas.trancarPendentes() } catch (_: Exception) { }
            try { Ferramentas.soltosParaRecentes() } catch (_: Exception) { }
            runOnUiThread {
                grupos = null
                selecionadas.clear()
                pastaAberta = f
                procurar()
            }
        }.start()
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
                    if (pastaAberta?.absolutePath?.startsWith(f.absolutePath) == true) pastaAberta = null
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
