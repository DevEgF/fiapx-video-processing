plugins {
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
		// Exclusões definidas em buildSrc/CoverageExclusions.kt, junto com as do JaCoCo.
		property("sonar.coverage.exclusions", CoverageExclusions.SONAR)
		property("sonar.cpd.exclusions", CoverageExclusions.SONAR_DUPLICATION)
	}
}
