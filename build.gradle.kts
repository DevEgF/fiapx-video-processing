plugins {
	// Os plugins dos serviços são resolvidos aqui uma vez só; cada serviço aplica os seus.
	alias(libs.plugins.kotlin.jvm) apply false
	alias(libs.plugins.kotlin.spring) apply false
	alias(libs.plugins.spring.boot) apply false
	alias(libs.plugins.spring.dependency.management) apply false
	alias(libs.plugins.sonarqube)
}

group = "com.fiapx"
version = "0.0.1"

val serviceNames = listOf("auth-service", "video-service", "processing-worker", "notification-service")

sonar {
	properties {
		property("sonar.projectKey", "DevEgF_fiapx-video-processing")
		property("sonar.organization", "devegf-soat-oficina")
		property("sonar.host.url", "https://sonarcloud.io")
		// Um relatório do JaCoCo por serviço; o Sonar junta os quatro.
		property(
			"sonar.coverage.jacoco.xmlReportPaths",
			serviceNames.joinToString(",") { "services/$it/build/reports/jacoco/test/jacocoTestReport.xml" },
		)
		// Só o ponto de entrada do Spring Boot e a borda (nginx e página estática) ficam fora da cobertura.
		property("sonar.coverage.exclusions", "**/*Application.kt,edge/**")
	}
}
