package com.fiapx.auth.support

import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

/**
 * Par RSA gerado na hora, gravado em PEM (PKCS#8 e X.509) num diretório temporário, no mesmo
 * formato do Secret `jwt-keys` do cluster. Nenhum arquivo de chave é versionado.
 */
object TestRsaKeys {

	data class PemFiles(val privateKey: Path, val publicKey: Path)

	fun generateKeyPair(bits: Int = 2048): KeyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(bits) }.genKeyPair()

	fun writePemFiles(keyPair: KeyPair = generateKeyPair()): PemFiles {
		val directory = Files.createTempDirectory("fiapx-jwt-")
		directory.toFile().deleteOnExit()
		val privateKey = directory.resolve("private.pem")
		val publicKey = directory.resolve("public.pem")
		Files.writeString(privateKey, pem("PRIVATE KEY", keyPair.private.encoded))
		Files.writeString(publicKey, pem("PUBLIC KEY", keyPair.public.encoded))
		privateKey.toFile().deleteOnExit()
		publicKey.toFile().deleteOnExit()
		return PemFiles(privateKey, publicKey)
	}

	private fun pem(label: String, der: ByteArray): String {
		val body = Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(der)
		return "-----BEGIN $label-----\n$body\n-----END $label-----\n"
	}
}
