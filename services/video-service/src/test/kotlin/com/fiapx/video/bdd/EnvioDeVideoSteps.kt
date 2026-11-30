package com.fiapx.video.bdd

import com.fiapx.video.support.IntegrationTest
import com.fiapx.video.support.TestData
import com.fiapx.video.support.TestJwt
import io.cucumber.java.pt.Dado
import io.cucumber.java.pt.E
import io.cucumber.java.pt.Entao
import io.cucumber.java.pt.Quando
import java.net.http.HttpResponse
import java.util.UUID
import kotlin.test.assertEquals

/**
 * Passos de `features/envio-de-video.feature`. Uma instância por cenário: o usuário e o token abaixo
 * pertencem ao cenário. Tudo passa pela API HTTP real.
 */
class EnvioDeVideoSteps : IntegrationTest() {

	private var token: String? = null
	private lateinit var response: HttpResponse<String>

	@Dado("um usuário autenticado")
	fun authenticatedUser() {
		token = TestJwt.token(UUID.randomUUID(), TestData.uniqueEmail("ana"))
	}

	@Dado("um usuário sem token")
	fun userWithoutToken() {
		token = null
	}

	@Quando("ele envia o vídeo {string}")
	fun sendsVideo(filename: String) {
		response = upload(token, filename, TestData.randomBytes(1024))
	}

	@Entao("a resposta tem o status {int}")
	fun responseHasStatus(status: Int) {
		assertEquals(status, response.statusCode(), response.body())
	}

	@E("o vídeo enviado está em estado {string}")
	fun sentVideoHasStatus(status: String) {
		assertEquals(status, bodyOf(response)["status"].stringValue())
	}

	@E("a listagem do usuário mostra o vídeo {string} como {string}")
	fun listShowsVideo(filename: String, status: String) {
		val items = bodyOf(get("/videos", token))["items"]
		val item = items.single { it["originalFilename"].stringValue() == filename }
		assertEquals(status, item["status"].stringValue())
		assertEquals(bodyOf(response)["id"].stringValue(), item["id"].stringValue())
	}

	@E("a resposta é o erro {string}")
	fun responseIsError(code: String) {
		assertEquals(code, bodyOf(response)["code"].stringValue())
	}
}
