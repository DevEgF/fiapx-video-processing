/** Única definição do que fica fora da cobertura: só o ponto de entrada do Spring Boot. */
object CoverageExclusions {
	// Padrões de classes compiladas, para o JaCoCo.
	val jacocoClasses = listOf("**/*Application.class", "**/*ApplicationKt.class")

	// Padrões de fontes, para o Sonar; `edge/**` é a borda (nginx e página estática).
	const val SONAR = "**/*Application.kt,edge/**"
}
