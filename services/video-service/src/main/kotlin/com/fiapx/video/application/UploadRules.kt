package com.fiapx.video.application

/** Regras de entrada do envio: extensões aceitas e o nome do arquivo como dado de exibição. */
internal object UploadRules {

	val ACCEPTED_EXTENSIONS: List<String> = listOf("mp4", "avi", "mov", "mkv", "wmv", "flv", "webm")

	private const val MAX_NAME_LENGTH = 255

	/**
	 * O nome que o usuário vê: sem componentes de caminho (`/` e `\`), sem caracteres de controle nem de formatação Unicode (categoria Cf, como U+202E, que inverte o texto), cortado em
	 * 255 pontos de código (o corte tira do começo do nome, para a extensão continuar visível). É só dado;
	 * nunca entra na chave do objeto.
	 */
	fun displayName(rawFilename: String): String {
		val lastComponent = rawFilename.substringAfterLast('/').substringAfterLast('\\')
		val printable = lastComponent.codePoints()
			.filter { !Character.isISOControl(it) && Character.getType(it) != Character.FORMAT.toInt() }
			.collect(::StringBuilder, StringBuilder::appendCodePoint, StringBuilder::append)
			.toString()
			.trim()
		if (printable.codePointCount(0, printable.length) <= MAX_NAME_LENGTH) return printable
		val suffix = if ('.' in printable) "." + printable.substringAfterLast('.') else ""
		val suffixLength = suffix.codePointCount(0, suffix.length)
		val keep = (MAX_NAME_LENGTH - suffixLength).coerceAtLeast(0)
		return printable.substring(0, printable.offsetByCodePoints(0, keep)) + suffix
	}

	/** A extensão em minúsculas se for uma das aceitas; `null` caso contrário. */
	fun extensionOf(displayName: String): String? {
		if ('.' !in displayName) return null
		return displayName.substringAfterLast('.').lowercase().takeIf { it in ACCEPTED_EXTENSIONS }
	}
}
