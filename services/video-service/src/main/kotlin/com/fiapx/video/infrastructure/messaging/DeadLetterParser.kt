package com.fiapx.video.infrastructure.messaging

import tools.jackson.databind.json.JsonMapper
import java.util.UUID

/**
 * Lê uma mensagem de `video.process.dlq`: o `video.uploaded` original, do qual só o `videoId` interessa (o resto vem
 * do banco). Uma mensagem que o worker rejeitou por ser malformada pode não ser JSON nem ter o campo:
 * [MalformedMessageException], e o consumidor a descarta sem laço.
 */
class DeadLetterParser(private val jsonMapper: JsonMapper) {

	fun videoIdOf(body: ByteArray): UUID = MessageFields.of(jsonMapper, body).uuid("videoId")
}
