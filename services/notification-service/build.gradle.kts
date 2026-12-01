plugins {
	id("fiapx.service-conventions")
}

// Dependências específicas deste serviço entram aqui; as comuns vêm do plugin de convenção.
dependencies {
	implementation(libs.spring.boot.starter.jdbc)
	implementation(libs.spring.boot.starter.flyway)
	implementation(libs.flyway.database.postgresql)
	runtimeOnly(libs.postgresql)
	implementation(libs.spring.boot.starter.amqp)
	implementation(libs.spring.boot.starter.mail)
	implementation(libs.angus.mail)

	testImplementation(libs.spring.boot.testcontainers)
	testImplementation(libs.testcontainers.postgresql)
	testImplementation(libs.testcontainers.rabbitmq)
	// O GreenMail traz o pacote completo do Jakarta Mail (as mesmas classes do angus-mail do starter) e o JUnit 4: fora do classpath.
	testImplementation(libs.greenmail) {
		exclude(group = "org.eclipse.angus", module = "jakarta.mail")
		exclude(group = "junit", module = "junit")
	}
}
