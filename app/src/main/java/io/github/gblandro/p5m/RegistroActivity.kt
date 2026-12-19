// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputFilter
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.metallic.chiaki.lib.RegistInfo
import com.metallic.chiaki.lib.Target
import com.metallic.chiaki.regist.RegistActivity
import com.metallic.chiaki.regist.RegistExecuteActivity
import kotlin.concurrent.thread

/**
 * Registrar o console, no lugar da tela do chiaki (dev.230).
 *
 * A tela de la pedia seis coisas que o app ja sabe ou consegue descobrir:
 * endereco do console, se era broadcast, qual PS4 ou PS5, o Account ID em
 * base64 e o PIN. Quase todo mundo travava no Account ID -- um texto de 12
 * caracteres que a pessoa tinha de obter em outro site, por conta propria.
 *
 * Aqui sobram duas decisoes humanas: *voce* esta logado? e *qual e o PIN*.
 *
 *  - O console e procurado sozinho ([ConsoleProbe]). Achou, so confirma; nao
 *    achou, cai no endereco manual.
 *  - A conta vem do login PSN que o app ja guarda ([PsnAuth]); o Account ID em
 *    base64 so aparece em "avancado", para quem nao quer ou nao pode entrar.
 *  - O PIN pode ser digitado aqui ou no celular ([PinRelay]).
 *
 * O registro em si continua sendo o do chiaki ([RegistExecuteActivity]): ela
 * fala com o console e grava no banco. Esta tela so monta o [RegistInfo].
 *
 * Erros aparecem junto do campo, ao enviar, e o foco vai ao primeiro invalido;
 * nada digitado se perde ao voltar do login ou de uma falha.
 */
class RegistroActivity: Activity()
{
	private lateinit var coluna: LinearLayout
	private val ui = Handler(Looper.getMainLooper())

	// Estado que sobrevive aos redesenhos da tela.
	private var achados: List<ConsoleProbe.Achado> = emptyList()
	private var procurando = true
	private var escolhido: ConsoleProbe.Achado? = null
	private var enderecoManual = ""
	private var usarEnderecoManual = false
	private var ps4 = false
	private var versaoPs4 = 0   // 0: >= 8.0, 1: >= 7.0 e < 8, 2: < 7.0
	private var accountIdManual = ""
	private var mostrarAvancado = false
	private var pin = ""
	private var erroHost: String? = null
	private var erroConta: String? = null
	private var erroPin: String? = null
	private var falhou = false
	private var concluido = false
	private var relay: PinRelay? = null
	private var aguardandoPinDoCelular = false

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		setTheme(android.R.style.Theme_Material_NoActionBar)
		val hostDado = intent.getStringExtra(RegistActivity.EXTRA_HOST)
		// O host dado de fora (console achado na lista, ainda sem registro) vale
		// mais que a busca: a pessoa ja escolheu qual.
		if(hostDado != null && hostDado != "255.255.255.255")
		{
			enderecoManual = hostDado
			usarEnderecoManual = true
			procurando = false
		}
		else
			procurar()
		render()
	}

	override fun onResume()
	{
		super.onResume()
		// Voltou do login PSN, de uma falha de registro ou do Bluetooth: a conta
		// pode ter mudado, entao se redesenha com o que existe agora.
		if(!isFinishing) render()
	}

	override fun onDestroy()
	{
		super.onDestroy()
		relay?.stop()
		ui.removeCallbacksAndMessages(null)
	}

	private fun procurar()
	{
		procurando = true
		thread(name = "p5m-registro-procura") {
			val lista = ConsoleProbe.procurar(this, 2500)
			ui.post {
				if(isDestroyed) return@post
				achados = lista
				procurando = false
				escolhido = lista.firstOrNull { it.ps5 } ?: lista.firstOrNull()
				ps4 = escolhido?.ps5 == false
				render()
			}
		}
	}

	// ------------------------------------------------------------------ tela

	private fun render()
	{
		val c = this
		// Guarda o que foi digitado antes de reconstruir a tela.
		campoPin?.let { pin = it.text.toString() }
		campoEndereco?.let { enderecoManual = it.text.toString() }
		campoConta?.let { accountIdManual = it.text.toString() }

		coluna = Pecas.tela(c, t("Registrar PS5", "Register your PS5"))
		coluna.addView(Pecas.texto(c, t(
			"Três passos, uns dois minutos. O registro é feito uma vez só por console.",
			"Three steps, about two minutes. You only register each console once.")).apply {
			setPadding(0, 0, 0, Estilo.dp(c, 14))
		})
		if(falhou) coluna.addView(cartaoDeFalha())
		coluna.addView(passoConsole())
		coluna.addView(passoConta())
		coluna.addView(passoPin())
		coluna.addView(Pecas.acaoPrincipal(c, t("Registrar", "Register")) { enviar() })
		coluna.addView(Pecas.rodape(c, t("Círculo  Voltar", "Circle  Back")))
	}

	private var campoPin: EditText? = null
	private var campoEndereco: EditText? = null
	private var campoConta: EditText? = null

	private fun passoConsole(): View
	{
		val c = this
		campoEndereco = null
		val selo = when
		{
			procurando -> Pecas.selo(c, Passo.TRABALHANDO, t("Procurando", "Searching"))
			usarEnderecoManual -> Pecas.selo(c, Passo.AVISO, t("Manual", "Manual"))
			escolhido != null -> Pecas.selo(c, Passo.OK, t("Encontrado", "Found"))
			else -> Pecas.selo(c, Passo.AVISO, t("Não achei", "Not found"))
		}
		return Pecas.cartao(c).apply {
			addView(Pecas.cabecalhoDePasso(c, "1", t("Console", "Console"), selo))
			when
			{
				procurando -> addView(dica(t("Procurando o PS5 na sua rede Wi-Fi…", "Looking for your PS5 on your Wi-Fi…")))
				usarEnderecoManual ->
				{
					addView(dica(t("Digite o endereço IP do PS5 (em Configurações > Rede > Ver status da conexão).",
							"Type your PS5 IP address (Settings > Network > Connection Status).")))
					val campo = campoDeTexto(c, "192.168.0.10", enderecoManual, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
					campoEndereco = campo
					erroHost?.let { addView(erro(it)) }
					addView(campo)
					if(achados.isNotEmpty()) addView(Pecas.acao(c, t("Usar o console encontrado", "Use the console I found")) {
						usarEnderecoManual = false; render() })
				}
				escolhido != null ->
				{
					achados.forEach { a -> addView(linhaDeConsole(a)) }
					addView(Pecas.acao(c, t("Não é este? Digitar o endereço", "Not this one? Type the address")) {
						usarEnderecoManual = true; render() })
				}
				else ->
				{
					addView(dica(t(
						"Nenhum console respondeu. Confira: PS5 ligado ou em repouso, Remote Play ativado, e o óculos na mesma rede Wi-Fi. Ou digite o endereço IP.",
						"No console answered. Check: PS5 on or in rest mode, Remote Play enabled, and the headset on the same Wi-Fi. Or type the IP address.")))
					addView(Pecas.acao(c, t("Procurar de novo", "Search again")) { procurar(); render() })
					addView(Pecas.acao(c, t("Digitar o endereço IP", "Type the IP address")) { usarEnderecoManual = true; render() })
				}
			}
			if(!procurando && !usarEnderecoManual && !ps4)
				addView(Pecas.acao(c, t("Este é um PS4", "This is a PS4")) { ps4 = true; render() })
			if(ps4)
				addView(Pecas.acao(c, t("Versão do PS4: ", "PS4 version: ") + nomeVersao()) { versaoPs4 = (versaoPs4 + 1) % 3; render() })
		}
	}

	private fun nomeVersao() = when(versaoPs4) { 0 -> "8.0+"; 1 -> "7.0 – 7.x"; else -> "< 7.0" }

	private fun linhaDeConsole(a: ConsoleProbe.Achado): View
	{
		val c = this
		val sel = escolhido?.ip == a.ip
		return LinearLayout(c).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(Estilo.dp(c, 16), Estilo.dp(c, 12), Estilo.dp(c, 16), Estilo.dp(c, 12))
			background = if(sel) Estilo.degradeDaMarca(c, 14, esmaecido = true) else Estilo.tocavel(c, 14)
			isFocusable = true; isClickable = true
			layoutParams = Estilo.margem(c, 10, 0)
			setOnClickListener { escolhido = a; ps4 = !a.ps5; render() }
			addView(Pecas.titulo(c, (a.nome ?: if(a.ps5) "PS5" else "PS4") + (if(sel) "  ✓" else "")))
			addView(Pecas.texto(c, "${a.ip} · " + (if(a.pronto) t("ligado", "on") else t("em repouso", "rest mode"))
					+ (a.jogo?.let { " · $it" } ?: "")).apply { setPadding(0, Estilo.dp(c, 2), 0, 0) })
		}
	}

	private fun passoConta(): View
	{
		val c = this
		campoConta = null
		val logado = PsnAuth.accountId(c) != null
		val selo = if(logado || accountIdManual.isNotBlank()) Pecas.selo(c, Passo.OK, t("Pronto", "Ready"))
				else Pecas.selo(c, Passo.PENDENTE, t("Falta", "Missing"))
		return Pecas.cartao(c).apply {
			addView(Pecas.cabecalhoDePasso(c, "2", t("Sua conta PlayStation", "Your PlayStation account"), selo))
			if(logado)
				addView(dica(t("Conta conectada. O código da conta é preenchido sozinho, sem digitar nada.",
						"Account connected. The account code is filled in for you; nothing to type.")))
			else
			{
				addView(dica(t("O PS5 precisa saber de qual conta é este óculos. Entre com a sua conta: o login acontece no celular, onde sua senha ou passkey funciona.",
						"The PS5 needs to know which account this headset belongs to. Sign in: it happens on your phone, where your password or passkey works.")))
				addView(Pecas.acao(c, t("Entrar com a conta PSN", "Sign in with your PSN account")) {
					startActivity(Intent(c, PsnRemoteActivity::class.java)) })
			}
			erroConta?.let { addView(erro(it)) }
			if(!logado)
			{
				addView(Pecas.acao(c, if(mostrarAvancado) t("Ocultar avançado", "Hide advanced") else t("Avançado: colar o Account ID", "Advanced: paste the Account ID")) {
					mostrarAvancado = !mostrarAvancado; render() })
				if(mostrarAvancado)
				{
					addView(dica(if(ps4 && versaoPs4 == 2) t("PS4 anterior à 7.0 usa o seu nome de usuário (ID online), com maiúsculas e minúsculas.",
							"A PS4 older than 7.0 uses your online ID (username), case-sensitive.")
						else t("Account ID: 8 bytes em base64.", "Account ID: 8 bytes in base64.")))
					val campo = campoDeTexto(c, "ID", accountIdManual, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
					campoConta = campo
					addView(campo)
				}
			}
		}
	}

	private fun passoPin(): View
	{
		val c = this
		val completo = pin.length == 8
		val selo = if(completo) Pecas.selo(c, Passo.OK, t("Digitado", "Entered")) else Pecas.selo(c, Passo.PENDENTE, t("Falta", "Missing"))
		return Pecas.cartao(c).apply {
			addView(Pecas.cabecalhoDePasso(c, "3", t("PIN do console", "Console PIN"), selo))
			addView(dica(if(ps4) t("No PS4: Configurações → Configurações de conexão do Remote Play → Adicionar dispositivo.",
					"On the PS4: Settings → Remote Play Connection Settings → Add Device.")
				else t("No PS5: Configurações → Sistema → Remote Play → Vincular dispositivo. O PS5 mostra um PIN de 8 dígitos que vale por uns 5 minutos.",
					"On the PS5: Settings → System → Remote Play → Link Device. The PS5 shows an 8-digit PIN that lasts about 5 minutes.")))
			val campo = campoDeTexto(c, "00000000", pin, InputType.TYPE_CLASS_NUMBER).apply {
				filters = arrayOf(InputFilter.LengthFilter(8))
				setTextSize(TypedValue.COMPLEX_UNIT_SP, 32f)
				gravity = Gravity.CENTER
				typeface = android.graphics.Typeface.MONOSPACE
				letterSpacing = 0.2f
			}
			campoPin = campo
			erroPin?.let { addView(erro(it)) }
			addView(campo)
			addView(Pecas.acao(c, if(aguardandoPinDoCelular) t("Esperando o PIN do celular…", "Waiting for the PIN from your phone…")
					else t("Digitar o PIN pelo celular", "Type the PIN on your phone")) { pinPeloCelular() })
			relay?.endereco?.let { e ->
				if(aguardandoPinDoCelular)
				{
					addView(dica(t("No navegador do celular (na mesma rede Wi-Fi), digite:", "In your phone's browser (same Wi-Fi), type:")))
					addView(TextView(c).apply {
						text = e; gravity = Gravity.CENTER; setTextColor(Estilo.VIOLETA_CLARO)
						setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); typeface = android.graphics.Typeface.MONOSPACE
						setPadding(0, Estilo.dp(c, 8), 0, 0)
					})
				}
			}
		}
	}

	private fun cartaoDeFalha(): View
	{
		val c = this
		return Pecas.cartao(c).apply {
			addView(Pecas.cabecalhoDePasso(c, Passo.FALHA.simbolo, t("O registro não funcionou", "Registration failed"),
					Pecas.selo(c, Passo.FALHA, t("Erro", "Error"))))
			addView(dica(t(
				"O motivo mais comum é o PIN: ele vale poucos minutos e só funciona uma vez. Gere um PIN novo no PS5 e digite de novo. Se continuar, confira se o PS5 e o óculos estão na mesma rede e se a conta é a mesma do console.",
				"The most common cause is the PIN: it lasts a few minutes and works once. Generate a new PIN on the PS5 and type it again. If it keeps failing, check the PS5 and headset are on the same network and the account matches the console.")))
		}
	}

	// ---------------------------------------------------------------- acoes

	private fun pinPeloCelular()
	{
		val ponte = relay ?: PinRelay(this).also { relay = it }
		val ok = ponte.start { recebido -> ui.post {
			aguardandoPinDoCelular = false
			pin = recebido
			relay?.stop(); relay = null
			render()
			campoPin?.requestFocus()
		} }
		if(!ok || ponte.endereco?.startsWith("?") == true)
		{
			erroPin = t("Não consegui abrir a página na rede. Digite o PIN aqui mesmo.",
					"Could not open the page on the network. Type the PIN here.")
			relay?.stop(); relay = null
		}
		else { aguardandoPinDoCelular = true; erroPin = null }
		render()
	}

	private fun enviar()
	{
		campoPin?.let { pin = it.text.toString() }
		campoEndereco?.let { enderecoManual = it.text.toString() }
		campoConta?.let { accountIdManual = it.text.toString() }
		erroHost = null; erroConta = null; erroPin = null

		val c = this
		val host: String
		val broadcast: Boolean
		when
		{
			usarEnderecoManual ->
			{
				host = enderecoManual.trim(); broadcast = false
				if(host.isEmpty()) erroHost = t("Digite o endereço IP do console.", "Type the console IP address.")
			}
			escolhido != null -> { host = escolhido!!.ip; broadcast = false }
			else -> { host = "255.255.255.255"; broadcast = true }
		}
		if(!usarEnderecoManual && escolhido == null && !procurando)
			erroHost = t("Nenhum console encontrado. Procure de novo ou digite o endereço IP.",
					"No console found. Search again or type the IP address.")

		val target = if(!ps4) Target.PS5_1 else when(versaoPs4) { 0 -> Target.PS4_10; 1 -> Target.PS4_9; else -> Target.PS4_8 }
		var accountId: ByteArray? = null
		var onlineId: String? = null
		if(target == Target.PS4_8)
		{
			onlineId = accountIdManual.trim().takeIf { it.isNotEmpty() }
			if(onlineId == null) erroConta = t("Digite o seu ID online da PSN.", "Type your PSN online ID.")
		}
		else
		{
			accountId = PsnAuth.accountId(c) ?: try { Base64.decode(accountIdManual.trim(), Base64.DEFAULT) } catch(e: IllegalArgumentException) { null }
			if(accountId == null || accountId.size != RegistInfo.ACCOUNT_ID_SIZE)
			{
				accountId = null
				erroConta = if(accountIdManual.isBlank()) t("Entre com a conta PSN, ou cole o Account ID em Avançado.", "Sign in with your PSN account, or paste the Account ID under Advanced.")
						else t("Esse Account ID não é válido (são 8 bytes em base64).", "That Account ID is not valid (8 bytes in base64).")
				if(accountIdManual.isNotBlank()) mostrarAvancado = true
			}
		}
		if(pin.length != 8) erroPin = t("O PIN tem 8 dígitos. Ele aparece na tela do PS5.", "The PIN has 8 digits. It is shown on the PS5 screen.")

		if(erroHost != null || erroConta != null || erroPin != null)
		{
			falhou = false
			render()
			// Foco no primeiro invalido.
			when { erroHost != null -> campoEndereco?.requestFocus(); erroConta != null -> campoConta?.requestFocus(); else -> campoPin?.requestFocus() }
			return
		}

		val info = RegistInfo(target, host, broadcast, onlineId, accountId, pin.toInt())
		startActivityForResult(Intent(c, RegistExecuteActivity::class.java).also {
			it.putExtra(RegistExecuteActivity.EXTRA_REGIST_INFO, info)
			if(intent.hasExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID))
				it.putExtra(RegistExecuteActivity.EXTRA_ASSIGN_MANUAL_HOST_ID,
						intent.getLongExtra(RegistActivity.EXTRA_ASSIGN_MANUAL_HOST_ID, 0L))
		}, PEDIDO_REGISTRO)
	}

	@Deprecated("Deprecated in Java")
	override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?)
	{
		@Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
		if(requestCode != PEDIDO_REGISTRO) return
		when(resultCode)
		{
			RESULT_OK -> { concluido = true; setResult(RESULT_OK); finish() }
			// O PIN gasto nao serve mais; o campo e limpo para nao reenviar o mesmo.
			else -> { falhou = resultCode == RegistExecuteActivity.RESULT_FAILED; pin = ""; render() }
		}
	}

	// ------------------------------------------------------------- pecas

	private fun dica(s: String) = Pecas.texto(this, s).apply { setPadding(0, Estilo.dp(context, 10), 0, Estilo.dp(context, 4)) }

	private fun erro(s: String) = TextView(this).apply {
		text = "✕  $s"
		setTextColor(Estilo.ALERTA)
		setTextSize(TypedValue.COMPLEX_UNIT_SP, Estilo.TAM_APOIO)
		setPadding(0, Estilo.dp(context, 6), 0, Estilo.dp(context, 6))
	}

	private fun campoDeTexto(c: Activity, dica: String, valor: String, tipo: Int) = EditText(c).apply {
		setHint(dica)
		setText(valor)
		inputType = tipo
		setSingleLine()
		setTextColor(Color.WHITE)
		setHintTextColor(Estilo.SECAO)
		setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
		background = Estilo.vidro(c, 1)
		val p = Estilo.dp(c, 14)
		setPadding(p, p, p, p)
		layoutParams = Estilo.margem(c, 8, 4)
	}

	companion object
	{
		private const val PEDIDO_REGISTRO = 7
	}
}
