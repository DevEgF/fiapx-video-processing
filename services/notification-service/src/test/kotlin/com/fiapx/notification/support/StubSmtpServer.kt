package com.fiapx.notification.support

import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Servidor SMTP mínimo de teste, para as respostas que o GreenMail não dá: saudação recusada (`421`) e recusa do
 * destinatário (`550 ... <endereço>`), como um servidor real faz. Fala o suficiente do protocolo para o cliente chegar lá.
 */
class StubSmtpServer(private val greeting: String, private val recipientReply: ((String) -> String)? = null) : AutoCloseable {

	private val server = ServerSocket(0)
	val port: Int = server.localPort

	init {
		thread(isDaemon = true, name = "stub-smtp") {
			while (!server.isClosed) {
				val client = try {
					server.accept()
				} catch (_: java.io.IOException) {
					return@thread
				}
				thread(isDaemon = true) { serve(client) }
			}
		}
	}

	private fun serve(client: Socket) = client.use {
		val reader = it.getInputStream().bufferedReader()
		val writer = it.getOutputStream().bufferedWriter()
		fun reply(text: String) {
			writer.write("$text\r\n")
			writer.flush()
		}
		reply(greeting)
		if (greeting[0] != '2') return@use
		while (true) {
			val line = reader.readLine() ?: return@use
			val command = line.uppercase()
			when {
				command.startsWith("EHLO") || command.startsWith("HELO") -> reply("250 stub")
				command.startsWith("MAIL") -> reply("250 ok")
				command.startsWith("RCPT") -> {
					val address = line.substringAfter('<').substringBefore('>')
					reply(recipientReply?.invoke(address) ?: "250 ok")
				}
				command.startsWith("DATA") -> reply("354 go")
				command.startsWith("QUIT") -> {
					reply("221 bye")
					return@use
				}
				else -> reply("250 ok")
			}
		}
	}

	override fun close() = server.close()
}
