package com.fiapx.notification.domain

/** Um e-mail de texto puro, pronto para sair. O remetente é do adaptador de envio (`app.mail.from`). */
data class EmailMessage(val to: String, val subject: String, val body: String)
