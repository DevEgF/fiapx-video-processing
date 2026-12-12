plugins {
	id("fiapx.service-conventions")
}

// Dependências específicas deste serviço entram aqui; as comuns vêm do plugin de convenção.
dependencies {
	implementation(libs.spring.boot.starter.security)
	implementation(libs.spring.security.oauth2.jose)
	implementation(libs.spring.boot.starter.data.jpa)
	implementation(libs.spring.boot.starter.flyway)
	implementation(libs.flyway.database.postgresql)
	runtimeOnly(libs.postgresql)

	testImplementation(libs.spring.boot.testcontainers)
	testImplementation(libs.testcontainers.postgresql)
}
