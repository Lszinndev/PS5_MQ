// SPDX-License-Identifier: AGPL-3.0-only
package io.github.gblandro.p5m

import java.util.Locale

/**
 * Texto na lingua de quem usa (dev.230).
 *
 * As telas novas de conexao falam com quem esta de oculos e nao sabe ler um
 * log; para essa pessoa, "No route to host" nao e informacao. Portugues quando
 * o aparelho esta em portugues, ingles no resto. Duas linguas escritas a mao
 * bastam: um arquivo de recursos por lingua tiraria o texto de perto do codigo
 * que o usa, e cada tela tem poucas frases.
 */
fun t(pt: String, en: String): String =
	if(Locale.getDefault().language == "pt") pt else en
