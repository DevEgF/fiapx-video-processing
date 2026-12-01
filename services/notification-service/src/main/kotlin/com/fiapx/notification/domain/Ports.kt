package com.fiapx.notification.domain

/** Porta de envio de e-mail. Falha do servidor de e-mail é exceção. */
interface EmailSender {
	fun send(message: EmailMessage)
}

interface NotificationRepository {

	/**
	 * Em **uma** transação: grava a linha de [notification] (a restrição `UNIQUE (video_id, type)` é a trava), executa
	 * [send] e confirma. Se já existe linha para o vídeo e o tipo, não executa [send] e devolve `false`. Se [send] lança,
	 * a transação é desfeita (nenhuma linha fica) e a exceção sobe. Duas chamadas ao mesmo tempo para o mesmo vídeo:
	 * a segunda espera a primeira terminar e então encontra a linha (ou, se a primeira falhou, envia ela mesma).
	 */
	fun sendOnce(notification: Notification, send: () -> Unit): Boolean
}
