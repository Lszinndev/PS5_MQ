// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.util.TypedValue
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** O estado de um passo da conexao. Sempre com simbolo e palavra: cor sozinha nao basta. */
enum class Passo(val simbolo: String, val cor: Int, val fundo: Int)
{
	PENDENTE("○", Estilo.SECUNDARIO, Color.argb(40, 255, 255, 255)),
	TRABALHANDO("◌", Estilo.VIOLETA_CLARO, Estilo.DESTAQUE_FUNDO),
	OK("✓", Estilo.OK, Estilo.OK_FUNDO),
	AVISO("!", Color.parseColor("#FCD34D"), Color.argb(70, 180, 130, 10)),
	FALHA("✕", Estilo.ALERTA, Estilo.ALERTA_FUNDO)
}

/** Quem esta conectado como controle, segundo o Android (e nao segundo o PS5). */
object Controles
{
	/** Nomes dos controles que o Quest enxerga agora. Vazio: nenhum, e o app nao recebe botao algum. */
	fun conectados(): List<String> = InputDevice.getDeviceIds().toList().mapNotNull { InputDevice.getDevice(it) }
		.filter { !it.isVirtual && (it.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD }
		.map { it.name }
		.distinct()

	fun observar(context: Context, aoMudar: () -> Unit): () -> Unit
	{
		val im = context.getSystemService(Context.INPUT_SERVICE) as InputManager
		val ouvinte = object: InputManager.InputDeviceListener
		{
			override fun onInputDeviceAdded(deviceId: Int) = aoMudar()
			override fun onInputDeviceRemoved(deviceId: Int) = aoMudar()
			override fun onInputDeviceChanged(deviceId: Int) = aoMudar()
		}
		im.registerInputDeviceListener(ouvinte, null)
		return { im.unregisterInputDeviceListener(ouvinte) }
	}
}

/**
 * As pecas das telas de conexao: tudo em cima do [Estilo], nada de cor nova.
 * Uma tela de conexao e feita de passos, e cada passo diz o que aconteceu, o
 * que fazer e se ja acabou -- o resto e enfeite.
 */
object Pecas
{
	fun dp(c: Context, v: Int) = Estilo.dp(c, v)

	/** A casca de toda tela: fundo em degrade, coluna que rola, marca e titulo no topo. */
	fun tela(activity: Activity, titulo: String): LinearLayout
	{
		val coluna = LinearLayout(activity).apply {
			orientation = LinearLayout.VERTICAL
			setPadding(dp(activity, 28), dp(activity, 22), dp(activity, 28), dp(activity, 28))
		}
		coluna.addView(Estilo.marca(activity, titulo, 26f).apply {
			setPadding(0, 0, 0, dp(activity, 14))
		})
		val rolagem = ScrollView(activity).apply {
			background = Estilo.fundoDaTela()
			isFillViewport = true
			addView(coluna, ViewGroup.LayoutParams(-1, -2))
		}
		activity.setContentView(rolagem)
		// Refazer a tela joga o foco fora; sem isto, quem navega com o controle
		// ficaria sem nada selecionado depois de cada passo. O foco vai ao
		// primeiro item acionavel, depois que a tela foi preenchida.
		rolagem.post { MenuController.ensureInstalledAndFocus(activity) }
		return coluna
	}

	fun cartao(c: Context, destaque: Boolean = false) = LinearLayout(c).apply {
		orientation = LinearLayout.VERTICAL
		setPadding(dp(c, 20), dp(c, 16), dp(c, 20), dp(c, 16))
		background = if(destaque) Estilo.degradeDaMarca(c, Estilo.RAIO, esmaecido = true) else Estilo.vidro(c, 1)
		layoutParams = Estilo.margem(c, 0, 12)
	}

	/** O selo de estado: simbolo + palavra, no tom do estado. */
	fun selo(c: Context, passo: Passo, palavra: String) = TextView(c).apply {
		text = "${passo.simbolo}  $palavra"
		setTextColor(passo.cor)
		setTextSize(TypedValue.COMPLEX_UNIT_SP, Estilo.TAM_APOIO)
		typeface = Estilo.MEDIA
		setPadding(dp(c, 12), dp(c, 5), dp(c, 12), dp(c, 5))
		background = Estilo.arredondado(c, passo.fundo, 20)
	}

	fun texto(c: Context, s: String, cor: Int = Estilo.SECUNDARIO, tam: Float = Estilo.TAM_APOIO) =
		TextView(c).apply {
			text = s
			setTextColor(cor)
			setTextSize(TypedValue.COMPLEX_UNIT_SP, tam)
			setLineSpacing(dp(c, 3).toFloat(), 1f)
		}

	fun titulo(c: Context, s: String) = TextView(c).apply {
		text = s
		setTextColor(Estilo.TEXTO)
		setTextSize(TypedValue.COMPLEX_UNIT_SP, Estilo.TAM_ITEM + 2f)
		typeface = Estilo.MEDIA
	}

	/** Linha de cabecalho de um passo: numero em disco, titulo, selo a direita. */
	fun cabecalhoDePasso(c: Context, numero: String, titulo: String, selo: View) = LinearLayout(c).apply {
		orientation = LinearLayout.HORIZONTAL
		gravity = Gravity.CENTER_VERTICAL
		addView(TextView(c).apply {
			text = numero
			gravity = Gravity.CENTER
			setTextColor(Color.WHITE)
			typeface = Estilo.NEGRITO
			setTextSize(TypedValue.COMPLEX_UNIT_SP, Estilo.TAM_ITEM)
			background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				colors = intArrayOf(Estilo.VIOLETA, Estilo.MAGENTA)
				orientation = GradientDrawable.Orientation.TL_BR
			}
		}, LinearLayout.LayoutParams(dp(c, 30), dp(c, 30)).apply { rightMargin = dp(c, 14) })
		addView(titulo(c, titulo), LinearLayout.LayoutParams(0, -2, 1f))
		addView(selo)
	}

	/** Botao de largura do conteudo, com margem em cima. */
	fun acao(c: Context, rotulo: String, onClick: () -> Unit) = Estilo.botao(c, rotulo, onClick).apply {
		layoutParams = Estilo.margem(c, 12, 0)
	}

	fun acaoPrincipal(c: Context, rotulo: String, onClick: () -> Unit) =
		Estilo.botaoPrincipal(c, rotulo, onClick).apply {
			layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(c, 14) }
		}

	/** Texto de ajuda no pe, com a saida sempre a vista (Voltar). */
	fun rodape(c: Context, s: String) = texto(c, s, Estilo.SECAO).apply {
		setPadding(dp(c, 4), dp(c, 14), 0, 0)
	}
}
