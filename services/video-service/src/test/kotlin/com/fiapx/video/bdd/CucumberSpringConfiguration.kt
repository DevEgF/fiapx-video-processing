package com.fiapx.video.bdd

import com.fiapx.video.support.IntegrationTest
import io.cucumber.spring.CucumberContextConfiguration

/**
 * Contexto do Spring dos cenários: a mesma configuração dos testes de integração (mesmas propriedades,
 * mesmos contêineres), então o contexto em cache deles é reaproveitado.
 */
@CucumberContextConfiguration
class CucumberSpringConfiguration : IntegrationTest()
