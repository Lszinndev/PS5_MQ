// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.content.Context
import android.util.Log
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import kotlin.concurrent.thread

/**
 * Digitar o PIN do registro no celular, e nao no headset (dev.230).
 *
 * O PIN tem oito digitos e vale por poucos minutos. Digita-lo apontando um
 * ponteiro para teclas num painel flutuante e a parte mais lenta do registro, e
 * o celular ja esta na mao -- e e nele que a pessoa esta lendo o PIN, se
 * anotou. A mesma ideia do [PsnLoginRelay]: o headset publica uma pagina na
 * rede local, e so o resultado volta.
 *
 * Mesmas garantias dele: sobe so enquanto a tela de registro esta aberta, cai no
 * instante em que o PIN chega, um socket e uma linha de requisicao, sem
 * biblioteca. O PIN so vale uma vez, e no PS5 correto, na mesma rede.
 */
class PinRelay(private val context: Context)
{
	private var server: ServerSocket? = null
	private var onPin: ((String) -> Unit)? = null

	/** O que se digita no celular, ja sem o esquema. */
	val endereco: String?
		get() = server?.let { "${enderecoLocal(context)}:${it.localPort}" }

	fun start(onPin: (String) -> Unit): Boolean
	{
		if(server != null) return true
		this.onPin = onPin
		return try
		{
			val socket = ServerSocket(PORTA)
			server = socket
			thread(name = "p5m-pin-relay", isDaemon = true) { servir(socket) }
			Log.i(TAG, "PIN: bridge up")
			true
		}
		catch(e: Exception)
		{
			Log.w(TAG, "PIN: could not open the bridge: ${e.message}")
			server = null
			false
		}
	}

	fun stop()
	{
		try { server?.close() } catch(e: Exception) { }
		server = null
		onPin = null
	}

	private fun servir(socket: ServerSocket)
	{
		while(!socket.isClosed)
		{
			val cliente = try { socket.accept() } catch(e: Exception) { return }
			try { responder(cliente) } catch(e: Exception) { Log.w(TAG, "PIN: ${e.message}") }
			finally { try { cliente.close() } catch(e: Exception) { } }
		}
	}

	private fun responder(cliente: Socket)
	{
		val caminho = primeiraLinhaHttp(cliente).split(" ").getOrNull(1) ?: "/"
		if(caminho.startsWith("/pin?"))
		{
			val pin = parametro(caminho, "pin").filter { it.isDigit() }
			if(pin.length != 8)
			{
				escrever(cliente.getOutputStream(), pagina(erro()))
				return
			}
			escrever(cliente.getOutputStream(), pagina(pronto()))
			onPin?.invoke(pin)
			return
		}
		escrever(cliente.getOutputStream(), pagina(inicio()))
	}

	private fun parametro(caminho: String, nome: String): String
	{
		for(par in caminho.substringAfter('?', "").split("&"))
		{
			val i = par.indexOf('=')
			if(i > 0 && par.substring(0, i) == nome)
				return try { URLDecoder.decode(par.substring(i + 1), "UTF-8") } catch(e: Exception) { par.substring(i + 1) }
		}
		return ""
	}

	private fun inicio() = """
		<h1>${t("PIN do PS5", "PS5 PIN")}</h1>
		<p class="sub">${t("Digite aqui o PIN de 8 dígitos que o PS5 mostra na tela. Ele chega no óculos na hora.",
			"Type the 8-digit PIN your PS5 shows. It reaches the headset right away.")}</p>
		<form action="/pin" method="get">
			<input name="pin" inputmode="numeric" pattern="[0-9]*" maxlength="9" autofocus
				autocomplete="off" placeholder="00000000">
			<button type="submit">${t("Enviar para o óculos", "Send to the headset")}</button>
		</form>"""

	private fun pronto() = """
		<h1>${t("Pronto", "Done")}</h1>
		<p class="sub">${t("O PIN chegou. Pode colocar o óculos de volta: o registro continua lá.",
			"The PIN arrived. Put the headset back on: registration continues there.")}</p>"""

	private fun erro() = """
		<h1>${t("PIN incompleto", "Incomplete PIN")}</h1>
		<p class="sub">${t("O PIN tem 8 dígitos. Confira o número na tela do PS5.",
			"The PIN has 8 digits. Check the number on the PS5 screen.")}</p>
		<p><a class="b" href="/">${t("Tentar de novo", "Try again")}</a></p>"""

	private fun pagina(corpo: String) = """<!doctype html>
<html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>P5M</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; padding:28px; color:#f1eefb; min-height:100vh;
         background:linear-gradient(160deg,#1a0f3d,#07040f);
         font:17px/1.5 system-ui,-apple-system,sans-serif; }
  h1 { font-size:26px; margin:0 0 8px; font-weight:300; }
  .sub { color:#b9b3d1; margin:0 0 24px; }
  input { width:100%; box-sizing:border-box; padding:16px; border-radius:14px;
          border:1px solid #4b3b8a; background:#120a2b; color:#fff;
          font:600 30px ui-monospace,monospace; letter-spacing:.25em;
          text-align:center; margin:0 0 14px; }
  button,.b { display:block; width:100%; box-sizing:border-box; padding:15px;
          border-radius:14px; border:0; text-align:center; text-decoration:none;
          background:linear-gradient(90deg,#7c3aed,#c026d3); color:#fff;
          font-size:17px; font-weight:600; }
</style></head><body>$corpo</body></html>"""

	private fun escrever(saida: OutputStream, corpo: String)
	{
		val bytes = corpo.toByteArray(Charsets.UTF_8)
		saida.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
				"Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray())
		saida.write(bytes)
		saida.flush()
	}

	private fun enderecoLocal(context: Context): String
	{
		try
		{
			val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
			val a = cm.getLinkProperties(cm.activeNetwork)?.linkAddresses
				?.firstOrNull { it.address is java.net.Inet4Address }?.address?.hostAddress
			if(a != null) return a
		}
		catch(e: Exception) { }
		return "?"
	}

	companion object
	{
		private const val TAG = "P5MVR"
		const val PORTA = 8767
	}
}
