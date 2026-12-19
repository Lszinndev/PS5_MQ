// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.LinearLayout

/**
 * Parear o controle sem sair do app (dev.230).
 *
 * O erro que mais pega: o DualSense fica pareado com o PS5 e o Quest nao o
 * enxerga, entao o app nao recebe botao algum e parece quebrado. Pareado com o
 * *headset*, ele funciona.
 *
 * A tela tem seis estados e so sai de um para outro por algo que a pessoa viu:
 *
 *   INSTRUCAO -> BUSCANDO -> LISTA -> PAREANDO -> CONECTADO
 *                                              \-> FALHA (com a saida pelos ajustes)
 *
 * A Horizon OS pode recusar a varredura ou o `createBond` a um app de terceiros;
 * nao ha como saber sem tentar. Quando recusa, a tela nao fica muda: leva aos
 * ajustes de Bluetooth do sistema, que sempre funcionam, com as mesmas
 * instrucoes na tela ao lado.
 */
class ParearControleActivity: Activity()
{
	private enum class Fase { INSTRUCAO, BUSCANDO, LISTA, PAREANDO, CONECTADO, FALHA }

	private lateinit var coluna: LinearLayout
	private val ui = Handler(Looper.getMainLooper())
	private var fase = Fase.INSTRUCAO
	private var motivoDaFalha = ""
	private var pareando: BluetoothDevice? = null
	private val achados = LinkedHashMap<String, BluetoothDevice>()
	private var adaptador: BluetoothAdapter? = null
	private var parar: (() -> Unit)? = null
	private var registrado = false

	private val receptor = object: BroadcastReceiver()
	{
		override fun onReceive(context: Context, intent: Intent)
		{
			when(intent.action)
			{
				BluetoothDevice.ACTION_FOUND ->
				{
					val d = dispositivo(intent) ?: return
					if(ehControle(d)) { achados[d.address] = d; if(fase == Fase.BUSCANDO) fase = Fase.LISTA; render() }
				}
				BluetoothAdapter.ACTION_DISCOVERY_FINISHED ->
				{
					if(fase == Fase.BUSCANDO) { fase = Fase.LISTA; render() }
				}
				BluetoothDevice.ACTION_BOND_STATE_CHANGED ->
				{
					val d = dispositivo(intent) ?: return
					if(d.address != pareando?.address) return
					when(intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR))
					{
						BluetoothDevice.BOND_BONDED -> esperarConexao()
						BluetoothDevice.BOND_NONE -> falhar(t(
							"O controle recusou o pareamento. Segure Criar + PS de novo até a luz piscar rápido e tente outra vez.",
							"The controller refused to pair. Hold Create + PS again until the light flashes fast, then retry."))
					}
				}
			}
		}
	}

	override fun onCreate(savedInstanceState: Bundle?)
	{
		super.onCreate(savedInstanceState)
		setTheme(android.R.style.Theme_Material_NoActionBar)
		adaptador = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
		parar = Controles.observar(this) { if(fase == Fase.CONECTADO || fase == Fase.INSTRUCAO) render() }
		render()
	}

	override fun onDestroy()
	{
		super.onDestroy()
		parar?.invoke()
		cancelarBusca()
		if(registrado) { try { unregisterReceiver(receptor) } catch(e: Exception) { }; registrado = false }
		ui.removeCallbacksAndMessages(null)
	}

	override fun onBackPressed()
	{
		// Voltar sai de qualquer estado, e cancela a busca em andamento.
		cancelarBusca()
		@Suppress("DEPRECATION") super.onBackPressed()
	}

	// ----------------------------------------------------------------- acoes

	private fun temPermissao() =
		Build.VERSION.SDK_INT < 31 ||
		(checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
		 checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED)

	private fun comecar()
	{
		if(adaptador == null || adaptador?.isEnabled != true)
			return falhar(t("O Bluetooth do óculos está desligado. Ligue em Ajustes e volte.",
					"Bluetooth is off on the headset. Turn it on in Settings and come back."))
		if(!temPermissao())
		{
			requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT), PEDIDO)
			return
		}
		achados.clear()
		// Controles ja pareados com o headset entram na lista de saida: nao
		// precisam ser achados, so conectados.
		try { adaptador?.bondedDevices?.filter { ehControle(it) }?.forEach { achados[it.address] = it } }
		catch(e: SecurityException) { }
		registrar()
		val ok = try { adaptador?.startDiscovery() == true } catch(e: SecurityException) { false }
		if(!ok)
			return falhar(t("O sistema não deixou o app procurar controles. Pareie pelos ajustes de Bluetooth do Quest.",
					"The system would not let the app scan. Pair from the Quest Bluetooth settings."))
		fase = Fase.BUSCANDO
		render()
		// Sem resposta em 30 s a lista aparece mesmo vazia: tela de espera sem
		// fim e pior que uma tela que diz "nao achei".
		ui.postDelayed({ if(fase == Fase.BUSCANDO) { cancelarBusca(); fase = Fase.LISTA; render() } }, 30_000L)
	}

	override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray)
	{
		super.onRequestPermissionsResult(requestCode, permissions, grantResults)
		if(requestCode != PEDIDO) return
		if(temPermissao()) comecar()
		else falhar(t("Sem a permissão de Bluetooth o app não consegue procurar. Dê a permissão ou pareie pelos ajustes do Quest.",
				"Without the Bluetooth permission the app cannot scan. Grant it or pair from the Quest settings."))
	}

	private fun parear(d: BluetoothDevice)
	{
		cancelarBusca()
		pareando = d
		if(d.bondState == BluetoothDevice.BOND_BONDED) return esperarConexao()
		fase = Fase.PAREANDO
		render()
		val ok = try { d.createBond() } catch(e: SecurityException) { false }
		if(!ok) falhar(t("O sistema recusou o pareamento por aqui. Use os ajustes de Bluetooth do Quest.",
				"The system refused pairing from here. Use the Quest Bluetooth settings."))
	}

	private fun esperarConexao()
	{
		fase = Fase.PAREANDO
		render()
		val limite = System.currentTimeMillis() + 12_000L
		val vigia = object: Runnable
		{
			override fun run()
			{
				if(isDestroyed) return
				if(Controles.conectados().isNotEmpty()) { fase = Fase.CONECTADO; render(); return }
				if(System.currentTimeMillis() > limite)
					return falhar(t("Pareou, mas o controle ainda não conectou. Aperte o botão PS uma vez e espere a luz ficar fixa.",
							"Paired, but the controller has not connected yet. Press the PS button once and wait for the light to go steady."))
				ui.postDelayed(this, 500L)
			}
		}
		ui.post(vigia)
	}

	private fun esquecer(d: BluetoothDevice)
	{
		val ok = try { d.javaClass.getMethod("removeBond").invoke(d) as? Boolean == true } catch(e: Exception) { false }
		if(ok) { achados.remove(d.address); render() } else abrirAjustes()
	}

	private fun falhar(motivo: String)
	{
		cancelarBusca()
		motivoDaFalha = motivo
		fase = Fase.FALHA
		render()
	}

	private fun cancelarBusca()
	{
		try { if(adaptador?.isDiscovering == true) adaptador?.cancelDiscovery() } catch(e: SecurityException) { }
	}

	private fun abrirAjustes()
	{
		try { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
		catch(e: Exception) { Log.w("P5MVR", "No Bluetooth settings screen: ${e.message}") }
	}

	private fun registrar()
	{
		if(registrado) return
		val f = IntentFilter().apply {
			addAction(BluetoothDevice.ACTION_FOUND)
			addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
			addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
		}
		if(Build.VERSION.SDK_INT >= 33) registerReceiver(receptor, f, Context.RECEIVER_EXPORTED)
		else registerReceiver(receptor, f)
		registrado = true
	}

	@Suppress("DEPRECATION")
	private fun dispositivo(i: Intent): BluetoothDevice? =
		if(Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
		else i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)

	/** Pelo nome (o que o fabricante anuncia) ou pela classe Bluetooth de gamepad/joystick. */
	private fun ehControle(d: BluetoothDevice): Boolean
	{
		val nome = try { d.name } catch(e: SecurityException) { null } ?: ""
		if(NOMES.any { nome.contains(it, ignoreCase = true) }) return true
		val classe = try { d.bluetoothClass } catch(e: SecurityException) { null } ?: return false
		return classe.deviceClass == BluetoothClass.Device.PERIPHERAL_NON_KEYBOARD_NON_POINTING ||
				classe.deviceClass == 0x0508 || classe.deviceClass == 0x0504
	}

	private fun nomeAmigavel(d: BluetoothDevice): String
	{
		val n = try { d.name } catch(e: SecurityException) { null }
		return when
		{
			n == null -> t("Controle sem nome", "Unnamed controller")
			n.contains("Wireless Controller", true) -> "DualSense / DualShock 4"
			else -> n
		}
	}

	// ------------------------------------------------------------------ tela

	private fun render()
	{
		if(isDestroyed) return
		coluna = Pecas.tela(this, t("Parear controle", "Pair controller"))
		val conectados = Controles.conectados()

		when(fase)
		{
			Fase.INSTRUCAO ->
			{
				if(conectados.isNotEmpty())
				{
					coluna.addView(cartaoOk(t("Já tem controle conectado", "A controller is already connected"),
							conectados.joinToString(" · ")))
					coluna.addView(Pecas.texto(this, t(
						"Está tudo certo por aqui. Se quiser trocar de controle, siga os passos abaixo.",
						"All good here. To switch controllers, follow the steps below.")))
				}
				coluna.addView(passos())
				coluna.addView(Pecas.acaoPrincipal(this, t("Procurar controle", "Search for controller")) { comecar() })
				coluna.addView(Pecas.acao(this, t("Abrir ajustes de Bluetooth do Quest", "Open the Quest Bluetooth settings")) { abrirAjustes() })
			}
			Fase.BUSCANDO ->
			{
				coluna.addView(cartaoPasso(Passo.TRABALHANDO, t("Procurando…", "Searching…"),
						t("Deixe o controle piscando rápido, perto do óculos. Leva até 30 segundos.",
								"Keep the controller flashing fast, close to the headset. Up to 30 seconds.")))
				coluna.addView(Pecas.acao(this, t("Cancelar", "Cancel")) { cancelarBusca(); fase = Fase.INSTRUCAO; render() })
			}
			Fase.LISTA ->
			{
				if(achados.isEmpty())
				{
					coluna.addView(cartaoPasso(Passo.AVISO, t("Nenhum controle encontrado", "No controller found"),
							t("Confira se ele está em modo de pareamento: segure Criar + PS até a luz piscar rápido. Se ele estava pareado com o PS5, desligue o PS5 antes.",
									"Check it is in pairing mode: hold Create + PS until the light flashes fast. If it was paired with the PS5, turn the PS5 off first.")))
				}
				else
				{
					coluna.addView(Estilo.secao(this, t("Toque no seu controle", "Tap your controller")))
					achados.values.forEach { d -> coluna.addView(linhaDeControle(d)) }
				}
				coluna.addView(Pecas.acaoPrincipal(this, t("Procurar de novo", "Search again")) { comecar() })
				coluna.addView(Pecas.acao(this, t("Pareamento pelos ajustes do Quest", "Pair from the Quest settings")) { abrirAjustes() })
			}
			Fase.PAREANDO ->
			{
				coluna.addView(cartaoPasso(Passo.TRABALHANDO, t("Conectando ao controle…", "Connecting to the controller…"),
						t("Não precisa apertar nada. Se a luz do controle ficar fixa, deu certo.",
								"No need to press anything. A steady light means it worked.")))
			}
			Fase.CONECTADO ->
			{
				coluna.addView(cartaoOk(t("Controle conectado", "Controller connected"), conectados.joinToString(" · ")))
				coluna.addView(Pecas.texto(this, t(
					"Agora o Quest recebe os botões. Lembre: ele fica pareado com o óculos, não com o PS5. Para jogar no PS5 de novo, pareie-o lá.",
					"The Quest now receives your buttons. Remember: it is paired to the headset, not the PS5. To play on the PS5 again, pair it there.")))
				coluna.addView(Pecas.acaoPrincipal(this, t("Concluir", "Done")) { finish() })
			}
			Fase.FALHA ->
			{
				coluna.addView(cartaoPasso(Passo.FALHA, t("Não deu para parear", "Could not pair"), motivoDaFalha))
				coluna.addView(Pecas.acaoPrincipal(this, t("Tentar de novo", "Try again")) { fase = Fase.INSTRUCAO; render() })
				coluna.addView(Pecas.acao(this, t("Abrir ajustes de Bluetooth do Quest", "Open the Quest Bluetooth settings")) { abrirAjustes() })
			}
		}
		coluna.addView(Pecas.rodape(this, t("Círculo  Voltar", "Circle  Back")))
	}

	private fun passos() = Pecas.cartao(this).apply {
		addView(Pecas.titulo(this@ParearControleActivity, t("Antes de procurar", "Before searching")))
		addView(Pecas.texto(this@ParearControleActivity, t(
			"1.  Se o controle está pareado com o PS5, desligue o PS5 ou esqueça o controle nele.\n" +
			"2.  Com o controle desligado, segure Criar + PS até a luz piscar rápido.\n" +
			"3.  Deixe-o perto do óculos e toque em Procurar.",
			"1.  If the controller is paired to the PS5, turn the PS5 off or forget the controller there.\n" +
			"2.  With the controller off, hold Create + PS until the light flashes fast.\n" +
			"3.  Keep it near the headset and tap Search.")).apply { setPadding(0, Estilo.dp(context, 8), 0, 0) })
	}

	private fun cartaoPasso(p: Passo, titulo: String, detalhe: String) = Pecas.cartao(this).apply {
		addView(Pecas.cabecalhoDePasso(this@ParearControleActivity, p.simbolo, titulo,
				Pecas.selo(this@ParearControleActivity, p, estadoPalavra(p))))
		addView(Pecas.texto(this@ParearControleActivity, detalhe).apply { setPadding(0, Estilo.dp(context, 10), 0, 0) })
	}

	private fun cartaoOk(titulo: String, detalhe: String) = cartaoPasso(Passo.OK, titulo, detalhe)

	private fun estadoPalavra(p: Passo) = when(p)
	{
		Passo.OK -> t("Pronto", "Ready")
		Passo.TRABALHANDO -> t("Em andamento", "Working")
		Passo.AVISO -> t("Atenção", "Attention")
		Passo.FALHA -> t("Erro", "Error")
		Passo.PENDENTE -> t("Pendente", "Pending")
	}

	private fun linhaDeControle(d: BluetoothDevice) = Pecas.cartao(this).apply {
		val ja = d.bondState == BluetoothDevice.BOND_BONDED
		addView(Pecas.titulo(this@ParearControleActivity, nomeAmigavel(d)))
		addView(Pecas.texto(this@ParearControleActivity,
				if(ja) t("Já pareado com este óculos", "Already paired with this headset") else t("Pronto para parear", "Ready to pair"))
				.apply { setPadding(0, Estilo.dp(context, 4), 0, 0) })
		addView(Pecas.acao(this@ParearControleActivity, if(ja) t("Conectar", "Connect") else t("Parear", "Pair")) { parear(d) })
		if(ja) addView(Pecas.acao(this@ParearControleActivity, t("Esquecer e parear de novo", "Forget and pair again")) { esquecer(d) })
	}

	companion object
	{
		private const val PEDIDO = 31
		private val NOMES = listOf("Wireless Controller", "DualSense", "DualShock", "Xbox", "8BitDo", "Gamepad", "Controller")
	}
}
