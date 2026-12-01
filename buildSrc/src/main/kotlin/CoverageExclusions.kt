/** Única definição do que fica fora da cobertura e da duplicação: ponto de entrada e o que não é código de regra. */
object CoverageExclusions {
	// Padrões de classes compiladas, para o JaCoCo.
	val jacocoClasses = listOf("**/*Application.class", "**/*ApplicationKt.class")

	// Padrões de fontes, para o Sonar: o ponto de entrada do Spring Boot e o que não é Kotlin de serviço
	// (borda e tela, scripts do fluxo completo e do deploy, manifestos e migrações SQL).
	const val SONAR = "**/*Application.kt,edge/**,e2e/**,scripts/**,infra/**,**/db/migration/**"

	// Duplicação: manifestos, migrações e a tela se parecem por natureza; código de regra não é excluído.
	const val SONAR_DUPLICATION = "edge/**,e2e/**,scripts/**,infra/**,**/db/migration/**"
}
