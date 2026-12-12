plugins {
	id("fiapx.service-conventions")
}

// Dependências específicas deste serviço entram aqui; as comuns vêm do plugin de convenção.
dependencies {
	implementation(libs.spring.boot.starter.security)
	implementation(libs.spring.boot.starter.oauth2.resource.server)
	implementation(libs.spring.security.oauth2.jose)
	implementation(libs.spring.boot.starter.jdbc)
	implementation(libs.spring.boot.starter.flyway)
	implementation(libs.flyway.database.postgresql)
	runtimeOnly(libs.postgresql)
	implementation(libs.spring.boot.starter.amqp)
	implementation(platform(libs.aws.sdk.bom))
	implementation(libs.aws.sdk.s3)

	testImplementation(libs.spring.boot.testcontainers)
	testImplementation(libs.testcontainers.postgresql)
	testImplementation(libs.testcontainers.rabbitmq)
	testImplementation(platform(libs.cucumber.bom))
	testImplementation(libs.cucumber.java)
	testImplementation(libs.cucumber.spring)
	testImplementation(libs.cucumber.junit.platform.engine)
	testImplementation(libs.junit.platform.suite)
}
