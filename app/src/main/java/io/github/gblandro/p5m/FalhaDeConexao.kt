// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.content.Context

/**
 * Por que a conexao caiu, dito em palavras de gente (dev.230).
 *
 * A libchiaki devolve um motivo de saida (`ChiakiQuitReason`) e uma frase em
 * ingles pensada para quem le log: "Ctrl failed to connect". No modo imersivo
 * a activity simplesmente se fechava, e a pessoa voltava ao menu sem saber se
 * o problema era dela, do Wi-Fi ou do console. Aqui cada motivo vira a causa
 * provavel e o que fazer -- e fica guardado para o menu mostrar na volta.
 *
 * Os numeros sao a ordem do enum em `lib/include/chiaki/session.h`. Se o
 * upstream inserir um valor no meio, o motivo cai em "inesperado" -- que e uma
 * resposta honesta -- e o teste em tools/ avisa antes de publicar.
 */
object FalhaDeConexao
{
	enum class Saida { ASSISTENTE, TENTAR_DE_NOVO, REINICIAR_PS5, ATUALIZAR, ENTRAR_PSN }

	data class Explicacao(val titulo: String, val causa: String, val saida: Saida, val espera: Int = 0)

	data class Registro(val explicacao: Explicacao, val detalhe: String?, val quando: Long)

	private const val PREFS = "p5m_connection"
	private const val VALIDADE_MS = 10 * 60 * 1000L

	fun explicar(motivo: Int): Explicacao = when(motivo)
	{
		3, 9 -> Explicacao(
			t("O PS5 recusou a conexão", "The PS5 refused the connection"),
			t("Isso acontece quando o Remote Play está desligado no console. Confira em Configurações → Sistema → Remote Play → Ativar Remote Play.",
				"This happens when Remote Play is turned off on the console. Check Settings → System → Remote Play → Enable Remote Play."),
			Saida.ASSISTENTE)
		4 -> Explicacao(
			t("O PS5 acha que o Remote Play ainda está em uso", "The PS5 thinks Remote Play is still in use"),
			t("Uma sessão anterior não fechou direito, por exemplo quando o app é encerrado pelo menu do sistema. O PS5 libera sozinho em cerca de 30 segundos. Se continuar, reinicie o PS5.",
				"A previous session did not close properly, for example when the app is closed from the system menu. The PS5 frees it by itself in about 30 seconds. If it persists, restart the PS5."),
			Saida.TENTAR_DE_NOVO, espera = 30)
		5 -> Explicacao(
			t("O Remote Play do PS5 travou", "Remote Play on the PS5 crashed"),
			t("Desligue o PS5 por completo (segure o botão até o segundo bipe), ligue de novo e tente outra vez.",
				"Turn the PS5 fully off (hold the button until the second beep), turn it on again and retry."),
			Saida.REINICIAR_PS5)
		6 -> Explicacao(
			t("O PS5 e o app não falam a mesma versão", "The PS5 and the app do not speak the same version"),
			t("O PS5 provavelmente recebeu uma atualização de sistema. Procure uma versão nova do P5M em Ajuda → Verificar atualizações.",
				"The PS5 probably got a system update. Look for a new P5M version under Help → Check for updates."),
			Saida.ATUALIZAR)
		8 -> Explicacao(
			t("Não consegui falar com o PS5", "Could not reach the PS5"),
			t("Ele pode estar desligado de vez (não em repouso), em outra rede Wi-Fi, ou ter mudado de endereço. O assistente confere cada ponto.",
				"It may be fully off (not in rest mode), on another Wi-Fi network, or have a different address. The assistant checks each one."),
			Saida.ASSISTENTE)
		11 -> Explicacao(
			t("O PS5 encerrou a sessão", "The PS5 ended the session"),
			t("Alguém pode ter usado o console, ou o Remote Play foi fechado nele. Dá para conectar de novo.",
				"Someone may have used the console, or Remote Play was closed on it. You can connect again."),
			Saida.TENTAR_DE_NOVO)
		13 -> Explicacao(
			t("A conexão pela internet falhou", "The internet connection failed"),
			t("Entre de novo na sua conta PSN e tente outra vez.", "Sign in to your PSN account again and retry."),
			Saida.ENTRAR_PSN)
		else -> Explicacao(
			t("A conexão caiu", "The connection dropped"),
			t("Não foi um erro que eu reconheça. Confira o Wi-Fi e tente de novo; se repetir, o assistente testa a rede e o console.",
				"This is not an error I recognise. Check the Wi-Fi and retry; if it repeats, the assistant tests the network and the console."),
			Saida.ASSISTENTE)
	}

	/** Chamado por quem encerra a sessao com erro. Guarda para o menu mostrar na volta. */
	fun registrar(context: Context, motivo: Int, detalhe: String?)
	{
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
			.putInt("failure_reason", motivo)
			.putString("failure_detail", detalhe)
			.putLong("failure_at", System.currentTimeMillis())
			.apply()
	}

	/** A falha recente ainda nao dispensada, ou nulo. */
	fun pendente(context: Context): Registro?
	{
		val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
		val quando = p.getLong("failure_at", 0L)
		if(quando == 0L || System.currentTimeMillis() - quando > VALIDADE_MS) return null
		return Registro(explicar(p.getInt("failure_reason", 0)), p.getString("failure_detail", null), quando)
	}

	fun dispensar(context: Context)
	{
		context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("failure_at").apply()
	}

	/** O texto do dialogo do modo janela: a causa e o que fazer, com o detalhe tecnico por ultimo. */
	fun texto(motivo: Int, detalhe: String?): String
	{
		val e = explicar(motivo)
		return e.titulo + "\n\n" + e.causa + (if(detalhe.isNullOrBlank()) "" else "\n\n" + detalhe)
	}
}
