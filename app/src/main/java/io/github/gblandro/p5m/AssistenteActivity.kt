// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import com.metallic.chiaki.common.MacAddress
import com.metallic.chiaki.common.RegisteredHost
import com.metallic.chiaki.common.ext.hexToByteArray
import com.metallic.chiaki.common.getDatabase
import com.metallic.chiaki.regist.RegistActivity
import kotlin.concurrent.thread

/**
 * Conectar ao PS5, passo a passo (dev.230).
 *
 * Quem trava na conexao quase nunca sabe *onde* travou: sao cinco coisas
 * independentes (controle, Wi-Fi, console, registro, conta) e a tela do chiaki
 * mostrava so o resultado de todas juntas -- uma lista vazia. Aqui cada uma
 * tem o seu passo, verificado de verdade e ao vivo, com a saida do proprio
 * passo ao lado. O proximo a resolver fica em destaque; "Jogar" so libera
 * quando nao falta nada, e quando nao libera diz o que falta.
 *
 * Nada aqui e bloqueante para quem ja esta tudo certo: a tela abre, confere em
 * dois segundos e mostra o "Jogar" aceso.
 */
class AssistenteActivity: Activity()
{
	private val ui = Handler(Looper.getMainLooper())
	private lateinit var coluna: LinearLayout

	private var verificando = true
	private var controles: List<String> = emptyList()
	private var rede = ConsoleProbe.Rede(ConsoleProbe.Banda.NENHUMA, -127, 0)
	private var achados: List<ConsoleProbe.Achado> = emptyList()
	private var registrados: List<RegisteredHost> = emptyList()
	private var qualidade: ConsoleProbe.Medida? = null
	private var medindo = 0          // 0: parado; 1..N: amostras ja enviadas
	private var mostrarChecklist = false
	private var parar: (() -> Unit)? = null

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		setTheme(android.R.style.Theme_Material_NoActionBar)
		parar = Controles.observar(this) { controles = Controles.conectados(); if(!verificando) render() }
		render()
	}

	override fun onResume()
	{
		super.onResume()
		// Voltou do pareamento, do registro ou do login: confere tudo de novo.
		verificar()
	}

	override fun onDestroy()
	{
		super.onDestroy()
		parar?.invoke()
		ui.removeCallbacksAndMessages(null)
	}

	private fun verificar()
	{
		verificando = true
		controles = Controles.conectados()
		render()
		thread(name = "p5m-assistente") {
			val r = ConsoleProbe.rede(this)
			val a = ConsoleProbe.procurar(this, 2000)
			val reg = try { getDatabase(this).registeredHostDao().getAll().blockingFirst() } catch(e: Exception) { emptyList() }
			ui.post {
				if(isDestroyed) return@post
				rede = r; achados = a; registrados = reg
				verificando = false
				render()
			}
		}
	}

	private fun medir()
	{
		val alvo = consoleAlvo() ?: return
		qualidade = null
		medindo = 1
		render()
		thread(name = "p5m-medida") {
			val m = ConsoleProbe.medir(alvo.ip, alvo.ps5, 20) { n -> ui.post { medindo = n; if(medindo % 5 == 0) render() } }
			ui.post { medindo = 0; qualidade = m; render() }
		}
	}

	// ------------------------------------------------------------- derivados

	private fun registradoDe(a: ConsoleProbe.Achado): RegisteredHost?
	{
		val id = a.id ?: return null
		val mac = try { MacAddress(id.hexToByteArray() ?: return null) } catch(e: Exception) { return null }
		return registrados.firstOrNull { it.serverMac.value == mac.value }
	}

	/** O console de que se fala: o que ja e registrado, senao o primeiro que respondeu. */
	private fun consoleAlvo() = achados.firstOrNull { registradoDe(it) != null } ?: achados.firstOrNull()

	private fun passoControle() = if(controles.isNotEmpty()) Passo.OK else Passo.AVISO
	private fun passoRede(): Passo = when
	{
		verificando -> Passo.TRABALHANDO
		rede.banda == ConsoleProbe.Banda.NENHUMA -> Passo.FALHA
		rede.banda == ConsoleProbe.Banda.GHZ_2_4 || (rede.banda != ConsoleProbe.Banda.CABO_OU_OUTRA && rede.barras <= 1) -> Passo.AVISO
		else -> Passo.OK
	}
	private fun passoConsole(): Passo = when
	{
		verificando -> Passo.TRABALHANDO
		achados.isNotEmpty() -> Passo.OK
		else -> Passo.AVISO
	}
	private fun passoRegistro(): Passo = when
	{
		verificando -> Passo.TRABALHANDO
		registrados.isEmpty() -> Passo.PENDENTE
		consoleAlvo()?.let { registradoDe(it) == null } == true -> Passo.PENDENTE
		else -> Passo.OK
	}

	private fun faltas(): List<String>
	{
		val f = ArrayList<String>()
		if(passoControle() != Passo.OK) f += t("controle", "controller")
		if(passoRegistro() != Passo.OK) f += t("registro do PS5", "PS5 registration")
		return f
	}

	// ------------------------------------------------------------------ tela

	private fun render()
	{
		if(isDestroyed) return
		val c = this
		coluna = Pecas.tela(c, t("Conectar ao PS5", "Connect to your PS5"))
		val destaque = listOf(passoControle(), passoRede(), passoConsole(), passoRegistro())
			.indexOfFirst { it != Passo.OK && it != Passo.TRABALHANDO }
		coluna.addView(Pecas.texto(c, if(verificando) t("Conferindo tudo…", "Checking everything…")
				else if(destaque < 0) t("Tudo certo. Pode jogar.", "All set. You can play.")
				else t("Falta pouco: resolva o passo em destaque.", "Almost there: take care of the highlighted step."),
				Estilo.TEXTO, Estilo.TAM_ITEM).apply { setPadding(0, 0, 0, Estilo.dp(c, 14)) })

		coluna.addView(cartaoControle(destaque == 0))
		coluna.addView(cartaoRede(destaque == 1))
		coluna.addView(cartaoConsole(destaque == 2))
		coluna.addView(cartaoRegistro(destaque == 3))
		coluna.addView(cartaoJogar())
		coluna.addView(Pecas.acao(c, t("Conferir tudo de novo", "Check everything again")) { verificar() })
		coluna.addView(Pecas.rodape(c, t("Círculo  Voltar", "Circle  Back")))
	}

	private fun palavra(p: Passo) = when(p)
	{
		Passo.OK -> t("Pronto", "Ready")
		Passo.TRABALHANDO -> t("Conferindo", "Checking")
		Passo.AVISO -> t("Atenção", "Attention")
		Passo.FALHA -> t("Erro", "Error")
		Passo.PENDENTE -> t("Pendente", "Pending")
	}

	private fun cartao(n: Int, titulo: String, p: Passo, realce: Boolean, detalhe: String): LinearLayout
	{
		val c = this
		return Pecas.cartao(c, realce).apply {
			addView(Pecas.cabecalhoDePasso(c, n.toString(), titulo, Pecas.selo(c, p, palavra(p))))
			addView(Pecas.texto(c, detalhe, if(realce) Estilo.TEXTO else Estilo.SECUNDARIO)
					.apply { setPadding(0, Estilo.dp(c, 10), 0, 0) })
		}
	}

	private fun cartaoControle(realce: Boolean): View
	{
		val p = passoControle()
		return cartao(1, t("Controle", "Controller"), p, realce,
			if(controles.isNotEmpty()) t("Conectado: ", "Connected: ") + controles.joinToString(" · ")
			else t("Nenhum controle conectado ao óculos. Sem ele o jogo não recebe botões. Controle pareado com o PS5 não aparece aqui.",
					"No controller connected to the headset. Without one the game gets no buttons. A controller paired to the PS5 does not show up here.")
		).apply {
			addView(if(p == Passo.OK) Pecas.acao(this@AssistenteActivity, t("Trocar de controle", "Switch controller")) { abrirPareamento() }
				else Pecas.acao(this@AssistenteActivity, t("Parear controle", "Pair controller")) { abrirPareamento() })
		}
	}

	private fun abrirPareamento() = startActivity(Intent(this, ParearControleActivity::class.java))

	private fun cartaoRede(realce: Boolean): View
	{
		val c = this
		val p = passoRede()
		val banda = when(rede.banda)
		{
			ConsoleProbe.Banda.GHZ_2_4 -> t("2,4 GHz", "2.4 GHz")
			ConsoleProbe.Banda.GHZ_5 -> "5 GHz"
			ConsoleProbe.Banda.GHZ_6 -> "6 GHz"
			else -> ""
		}
		val texto = when
		{
			verificando -> t("Olhando o Wi-Fi…", "Looking at the Wi-Fi…")
			rede.banda == ConsoleProbe.Banda.NENHUMA -> t("O óculos está sem rede. Conecte-o ao Wi-Fi da sua casa, o mesmo do PS5.",
					"The headset has no network. Connect it to your home Wi-Fi, the same as the PS5.")
			rede.banda == ConsoleProbe.Banda.CABO_OU_OUTRA -> t("Rede conectada.", "Network connected.")
			rede.banda == ConsoleProbe.Banda.GHZ_2_4 -> t("Wi-Fi de $banda. Funciona, mas costuma picotar a imagem. Se o seu roteador tem rede 5 GHz, conecte o óculos nela.",
					"$banda Wi-Fi. It works but often stutters. If your router has a 5 GHz network, join it.")
			rede.barras <= 1 -> t("Wi-Fi de $banda, mas o sinal está fraco (${rede.sinalDbm} dBm). Chegue mais perto do roteador.",
					"$banda Wi-Fi, but the signal is weak (${rede.sinalDbm} dBm). Move closer to the router.")
			else -> t("Wi-Fi de $banda, sinal bom (${rede.sinalDbm} dBm).", "$banda Wi-Fi, good signal (${rede.sinalDbm} dBm).")
		}
		return cartao(2, t("Rede Wi-Fi", "Wi-Fi network"), p, realce, texto).apply {
			val alvo = consoleAlvo()
			val m = qualidade
			if(medindo > 0)
				addView(Pecas.texto(c, t("Medindo a conexão com o PS5… $medindo de 20", "Measuring the link to the PS5… $medindo of 20"), Estilo.VIOLETA_CLARO)
						.apply { setPadding(0, Estilo.dp(c, 10), 0, 0) })
			else if(m != null)
			{
				val ruim = m.recebidos == 0 || m.perda > 5 || m.rttMedioMs > 40
				val medio = m.perda > 1 || m.rttMedioMs > 15
				addView(Pecas.selo(c, if(ruim) Passo.FALHA else if(medio) Passo.AVISO else Passo.OK,
						if(ruim) t("Conexão ruim", "Poor link") else if(medio) t("Conexão razoável", "Fair link") else t("Conexão ótima", "Excellent link"))
						.apply { layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = Estilo.dp(c, 10) } })
				addView(Pecas.texto(c, if(m.recebidos == 0)
						t("O PS5 não respondeu a nenhum teste. Ele pode ter entrado em repouso ou a rede bloqueia a conversa entre aparelhos.",
								"The PS5 answered none of the tests. It may have gone to rest mode or the network blocks device-to-device traffic.")
					else t("Perda de ${m.perda}%, atraso médio de ${m.rttMedioMs} ms (máximo ${m.rttMaxMs} ms). ", "Loss ${m.perda}%, average delay ${m.rttMedioMs} ms (max ${m.rttMaxMs} ms). ") +
						(if(ruim) t("Isso vai picotar. Chegue mais perto do roteador, use 5 GHz ou ligue o PS5 no roteador por cabo.",
								"That will stutter. Move closer to the router, use 5 GHz, or wire the PS5 to the router.")
						else if(medio) t("Dá para jogar; para melhorar, use 5 GHz e fique mais perto do roteador.", "Playable; to improve, use 5 GHz and stay closer to the router.")
						else t("Excelente para jogar.", "Excellent for playing.")), Estilo.SECUNDARIO)
						.apply { setPadding(0, Estilo.dp(c, 8), 0, 0) })
			}
			if(alvo != null && medindo == 0)
				addView(Pecas.acao(c, t("Testar a qualidade da conexão com o PS5", "Test the link quality to the PS5")) { medir() })
			else if(alvo == null && !verificando)
				addView(Pecas.texto(c, t("O teste de qualidade precisa que o PS5 seja encontrado (passo 3).", "The quality test needs the PS5 to be found (step 3)."), Estilo.SECAO)
						.apply { setPadding(0, Estilo.dp(c, 10), 0, 0) })
		}
	}

	private fun cartaoConsole(realce: Boolean): View
	{
		val c = this
		val p = passoConsole()
		val a = consoleAlvo()
		val texto = when
		{
			verificando -> t("Procurando o PS5 na sua rede…", "Looking for the PS5 on your network…")
			a != null -> (a.nome ?: if(a.ps5) "PS5" else "PS4") + " · ${a.ip} · " +
					(if(a.pronto) t("ligado", "on") else t("em repouso (acorda sozinho ao conectar)", "in rest mode (wakes up when you connect)"))
			else -> t("Nenhum console respondeu. Confira o checklist do PS5 abaixo. Se estiver fora de casa, use a conexão pela internet.",
					"No console answered. Go through the PS5 checklist below. If you are away from home, use the internet connection.")
		}
		return cartao(3, t("Console na rede", "Console on the network"), p, realce, texto).apply {
			if(!verificando)
			{
				if(a == null && PsnAuth.isLoggedIn(c))
					addView(Pecas.acao(c, t("Conectar pela internet (PSN)", "Connect over the internet (PSN)")) {
						startActivity(Intent(c, PsnRemoteActivity::class.java)) })
				addView(Pecas.acao(c, t("Procurar de novo", "Search again")) { verificar() })
				addView(Pecas.acao(c, if(mostrarChecklist) t("Esconder o checklist do PS5", "Hide the PS5 checklist") else t("Checklist de ajustes do PS5", "PS5 settings checklist")) {
					mostrarChecklist = !mostrarChecklist; render() })
				if(mostrarChecklist) addView(checklist())
			}
		}
	}

	private fun checklist(): View
	{
		val c = this
		return LinearLayout(c).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(0, Estilo.dp(c, 12), 0, 0)
			val itens = listOf(
				t("Remote Play ligado", "Remote Play on") to t("Configurações → Sistema → Remote Play → Ativar Remote Play", "Settings → System → Remote Play → Enable Remote Play"),
				t("Ligar o PS5 pela rede", "Turn on the PS5 from the network") to t("Configurações → Sistema → Economia de energia → Recursos disponíveis no modo de repouso → Ativar ligar o PS5 a partir da rede", "Settings → System → Power Saving → Features Available in Rest Mode → Enable Turning on PS5 from Network"),
				t("Rede ativa em repouso", "Network on in rest mode") to t("Na mesma tela: Permanecer conectado à internet", "Same screen: Stay Connected to the Internet"),
				t("Mesma rede do óculos", "Same network as the headset") to t("O PS5 e o Quest precisam estar no mesmo Wi-Fi, e não numa rede de convidados.", "The PS5 and the Quest must be on the same Wi-Fi, not a guest network."),
				t("IP fixo (opcional)", "Fixed IP (optional)") to t("No roteador, reserve um IP para o PS5. Assim o registro não se perde se o endereço mudar.", "On the router, reserve an IP for the PS5, so registration survives an address change."))
			itens.forEachIndexed { i, (titulo, caminho) ->
				addView(Pecas.texto(c, "${i + 1}.  $titulo", Estilo.TEXTO, Estilo.TAM_APOIO + 1f))
				addView(Pecas.texto(c, caminho, Estilo.SECUNDARIO).apply { setPadding(Estilo.dp(c, 22), Estilo.dp(c, 2), 0, Estilo.dp(c, 10)) })
			}
		}
	}

	private fun cartaoRegistro(realce: Boolean): View
	{
		val c = this
		val p = passoRegistro()
		val a = consoleAlvo()
		val texto = when
		{
			verificando -> t("Conferindo os consoles registrados…", "Checking registered consoles…")
			registrados.isEmpty() -> t("Nenhum PS5 registrado ainda. O registro é feito uma vez só e leva uns dois minutos.", "No PS5 registered yet. You only do this once and it takes about two minutes.")
			a != null && registradoDe(a) == null -> t("Este PS5 ainda não foi registrado neste óculos.", "This PS5 is not registered on this headset yet.")
			else -> registrados.size.toString() + t(" console(s) registrado(s): ", " registered console(s): ") +
					registrados.joinToString(" · ") { it.serverNickname ?: "PS" }
		}
		return cartao(4, t("Registro", "Registration"), p, realce, texto).apply {
			if(!verificando)
				addView(Pecas.acao(c, if(p == Passo.OK) t("Registrar outro console", "Register another console") else t("Registrar PS5", "Register PS5")) {
					startActivity(Intent(c, RegistroActivity::class.java).also {
						val alvo = consoleAlvo()
						if(alvo != null && registradoDe(alvo) == null) it.putExtra(RegistActivity.EXTRA_HOST, alvo.ip)
					}) })
		}
	}

	private fun cartaoJogar(): View
	{
		val c = this
		val f = faltas()
		val pronto = f.isEmpty() && !verificando
		return Pecas.cartao(c).apply {
			addView(Pecas.cabecalhoDePasso(c, "5", t("Jogar", "Play"),
					Pecas.selo(c, if(pronto) Passo.OK else Passo.PENDENTE, if(pronto) t("Liberado", "Unlocked") else t("Bloqueado", "Locked"))))
			addView(Pecas.texto(c, if(pronto) t("Tudo pronto. Toque para conectar: se o PS5 estiver em repouso, ele acorda sozinho.",
						"All set. Tap to connect: if the PS5 is in rest mode it wakes up on its own.")
					else if(verificando) t("Conferindo…", "Checking…")
					else t("Falta: ", "Missing: ") + f.joinToString(", ") + ".").apply { setPadding(0, Estilo.dp(c, 10), 0, 0) })
			val botao = Pecas.acaoPrincipal(c, t("Jogar", "Play")) { jogar() }
			botao.isEnabled = pronto
			botao.alpha = if(pronto) 1f else 0.4f
			addView(botao)
		}
	}

	private fun jogar()
	{
		startActivity(Intent().setComponent(ComponentName(packageName, CHIAKI_MAIN_ACTIVITY))
			.putExtra(EXTRA_CONECTAR_SOZINHO, true))
	}

	companion object
	{
		/** Pede a lista de consoles que conecte sozinha quando achar o console registrado. */
		const val EXTRA_CONECTAR_SOZINHO = "p5m_connect_automatically"
		private const val CHIAKI_MAIN_ACTIVITY = "com.metallic.chiaki.main.MainActivity"
	}
}
