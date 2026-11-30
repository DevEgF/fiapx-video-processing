plugins {
	id("fiapx.service-conventions")
}

// Dependências específicas deste serviço entram aqui; as comuns vêm do plugin de convenção.
dependencies {
	implementation(libs.spring.boot.starter.amqp)
	implementation(platform(libs.aws.sdk.bom))
	implementation(libs.aws.sdk.s3)

	testImplementation(libs.spring.boot.testcontainers)
	testImplementation(libs.testcontainers.rabbitmq)
}
