// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Procura o console na rede e mede o caminho ate ele (dev.230).
 *
 * E o mesmo "SRCH" que a libchiaki manda (`lib/src/discovery.c`): um datagrama
 * UDP de texto, porta 9302 para PS5 e 987 para PS4. O console responde com
 * `HTTP/1.1 200 Ok` quando esta ligado e `620 Server Standby` em repouso, mais
 * o nome, o id (o MAC) e o que esta rodando.
 *
 * Feito em Kotlin, e nao pelo servico nativo do chiaki, por dois motivos: o
 * servico nativo so responde dentro da lista de consoles (nao ha como pergunta-lo
 * de uma tela de diagnostico), e para *medir* precisamos mandar varias
 * perguntas ao mesmo console e cronometrar cada resposta -- que e exatamente o
 * que da perda de pacotes e atraso, sem precisar de root nem de ICMP.
 *
 * Bloqueante: chame de uma thread, nunca da principal.
 */
object ConsoleProbe
{
	private const val PS5_PORT = 9302
	private const val PS4_PORT = 987
	private const val PS5_VERSION = "00030010"
	private const val PS4_VERSION = "00020020"

	data class Achado(
		val ip: String,
		val nome: String?,
		/** O MAC em hexadecimal minusculo, sem separadores; some quando o console nao diz. */
		val id: String?,
		val ps5: Boolean,
		/** Ligado e pronto. Falso: em repouso (so acorda). */
		val pronto: Boolean,
		val jogo: String?)

	data class Medida(val enviados: Int, val recebidos: Int, val rttMedioMs: Int, val rttMaxMs: Int)
	{
		val perda get() = if(enviados == 0) 0 else 100 * (enviados - recebidos) / enviados
	}

	private fun pacote(ps5: Boolean) =
		"SRCH * HTTP/1.1\ndevice-discovery-protocol-version:${if(ps5) PS5_VERSION else PS4_VERSION}\n"
			.toByteArray(Charsets.UTF_8)

	/** O endereco de broadcast da rede em que o aparelho esta; o geral, se nao der para saber. */
	private fun broadcast(context: Context): InetAddress
	{
		try
		{
			val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
			val props = cm.getLinkProperties(cm.activeNetwork)
			val ender = props?.linkAddresses?.firstOrNull { it.address is Inet4Address }
			if(ender != null)
			{
				val ip = ender.address.address
				val mascara = (-1 shl (32 - ender.prefixLength))
				val inteiro = ((ip[0].toInt() and 255) shl 24) or ((ip[1].toInt() and 255) shl 16) or
						((ip[2].toInt() and 255) shl 8) or (ip[3].toInt() and 255)
				val b = inteiro or mascara.inv()
				return InetAddress.getByAddress(byteArrayOf((b ushr 24).toByte(), (b ushr 16).toByte(),
						(b ushr 8).toByte(), b.toByte()))
			}
		}
		catch(e: Exception) { /* cai no broadcast geral */ }
		return InetAddress.getByName("255.255.255.255")
	}

	private fun ler(dado: DatagramPacket, de: String): Achado?
	{
		val linhas = String(dado.data, 0, dado.length, Charsets.UTF_8).split("\n")
		val primeira = linhas.firstOrNull() ?: return null
		val pronto = when
		{
			primeira.contains(" 200") -> true
			primeira.contains(" 620") -> false
			else -> return null
		}
		val campos = HashMap<String, String>()
		for(l in linhas.drop(1))
		{
			val i = l.indexOf(':')
			if(i > 0) campos[l.substring(0, i).trim()] = l.substring(i + 1).trim()
		}
		val ps5 = campos["device-discovery-protocol-version"] == PS5_VERSION
		return Achado(de, campos["host-name"], campos["host-id"]?.lowercase()?.replace(":", ""),
				ps5, pronto, campos["running-app-name"])
	}

	/** Pergunta a rede inteira e junta quem responde dentro do prazo. */
	fun procurar(context: Context, prazoMs: Int = 2000): List<Achado>
	{
		val achados = LinkedHashMap<String, Achado>()
		try
		{
			DatagramSocket().use { s ->
				s.broadcast = true
				val alvo = broadcast(context)
				fun perguntar()
				{
					for((ps5, porta) in listOf(true to PS5_PORT, false to PS4_PORT))
					{
						val p = pacote(ps5)
						try { s.send(DatagramPacket(p, p.size, alvo, porta)) } catch(e: Exception) { }
					}
				}
				perguntar()
				val fim = System.currentTimeMillis() + prazoMs
				var reenviado = false
				val buf = ByteArray(2048)
				while(System.currentTimeMillis() < fim)
				{
					s.soTimeout = 250
					val d = DatagramPacket(buf, buf.size)
					try
					{
						s.receive(d)
						ler(d, d.address.hostAddress ?: continue)?.let { achados[it.ip] = it }
					}
					catch(e: SocketTimeoutException)
					{
						// UDP perde pacote; uma segunda pergunta no meio do prazo
						// pega o console que nao ouviu a primeira.
						if(!reenviado && achados.isEmpty()) { reenviado = true; perguntar() }
					}
				}
			}
		}
		catch(e: Exception) { /* sem rede: lista vazia, e o chamador explica */ }
		return achados.values.toList()
	}

	/**
	 * Manda [amostras] perguntas ao console e cronometra cada resposta. Perda
	 * alta ou atraso alto aqui e a causa de quase todo stream picotado.
	 */
	fun medir(ip: String, ps5: Boolean, amostras: Int = 20,
			progresso: ((Int) -> Unit)? = null): Medida
	{
		var recebidos = 0
		var soma = 0L
		var maximo = 0L
		try
		{
			DatagramSocket().use { s ->
				val alvo = InetAddress.getByName(ip)
				val porta = if(ps5) PS5_PORT else PS4_PORT
				val p = pacote(ps5)
				val buf = ByteArray(2048)
				s.soTimeout = 400
				for(i in 0 until amostras)
				{
					val t0 = System.nanoTime()
					try
					{
						s.send(DatagramPacket(p, p.size, alvo, porta))
						s.receive(DatagramPacket(buf, buf.size))
						val ms = (System.nanoTime() - t0) / 1_000_000L
						recebidos++; soma += ms; if(ms > maximo) maximo = ms
					}
					catch(e: SocketTimeoutException) { }
					progresso?.invoke(i + 1)
					try { Thread.sleep(60) } catch(e: InterruptedException) { return@use }
				}
			}
		}
		catch(e: Exception) { }
		return Medida(amostras, recebidos, if(recebidos == 0) 0 else (soma / recebidos).toInt(), maximo.toInt())
	}

	// ----------------------------------------------------------------- Wi-Fi

	enum class Banda { NENHUMA, GHZ_2_4, GHZ_5, GHZ_6, CABO_OU_OUTRA }

	data class Rede(val banda: Banda, val sinalDbm: Int, val velocidadeMbps: Int)
	{
		/** De 0 (nada) a 4 (excelente), como as barrinhas do sistema. */
		val barras get() = WifiManager.calculateSignalLevel(sinalDbm, 5)
	}

	@Suppress("DEPRECATION")
	fun rede(context: Context): Rede
	{
		val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
		val caps = cm.getNetworkCapabilities(cm.activeNetwork)
			?: return Rede(Banda.NENHUMA, -127, 0)
		if(!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))
			return Rede(Banda.CABO_OU_OUTRA, -50, 0)
		val info = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
			.connectionInfo ?: return Rede(Banda.CABO_OU_OUTRA, -60, 0)
		val f = info.frequency
		val banda = when
		{
			f in 2400..2500 -> Banda.GHZ_2_4
			f in 4900..5900 -> Banda.GHZ_5
			f >= 5925 -> Banda.GHZ_6
			else -> Banda.CABO_OU_OUTRA
		}
		return Rede(banda, info.rssi, info.linkSpeed)
	}
}
