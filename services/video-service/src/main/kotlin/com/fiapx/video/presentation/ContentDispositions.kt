package com.fiapx.video.presentation

/** Monta o cabeçalho `Content-Disposition` de download a partir de um nome já sem aspas, barras, quebras de linha nem controles. */
internal object ContentDispositions {

	/**
	 * Nome só com ASCII imprimível: `attachment; filename="nome"`. Com outros caracteres: `filename` com uma alternativa ASCII
	 * (cada caractere fora do conjunto vira `_`, e `%` também, que alguns clientes decodificam) e `filename*` com o nome real em
	 * UTF-8 codificado em porcentagem (RFC 6266 e 5987).
	 */
	fun attachment(filename: String): String {
		val fallback = filename.codePoints()
			.map { if (it in PRINTABLE_ASCII && it != QUOTE && it != BACKSLASH && it != PERCENT) it else UNDERSCORE }
			.collect(::StringBuilder, StringBuilder::appendCodePoint, StringBuilder::append)
			.toString()
		if (fallback == filename) return "attachment; filename=\"$filename\""
		return "attachment; filename=\"$fallback\"; filename*=UTF-8''${percentEncode(filename)}"
	}

	private fun percentEncode(value: String): String {
		val encoded = StringBuilder()
		for (byte in value.toByteArray(Charsets.UTF_8)) {
			val unsigned = byte.toInt() and 0xFF
			if (unsigned.toChar() in ATTRIBUTE_CHARACTERS) encoded.append(unsigned.toChar()) else encoded.append('%').append("%02X".format(unsigned))
		}
		return encoded.toString()
	}

	private const val QUOTE = '"'.code
	private const val BACKSLASH = '\\'.code
	private const val PERCENT = '%'.code
	private const val UNDERSCORE = '_'.code
	private val PRINTABLE_ASCII = 0x20..0x7E

	/** `attr-char` da RFC 5987: letras, dígitos e `!#$&+-.^_`|~`. */
	private val ATTRIBUTE_CHARACTERS: Set<Char> = (('a'..'z') + ('A'..'Z') + ('0'..'9') + "!#$&+-.^_`|~".toList()).toSet()
}
