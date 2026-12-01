// Convenções comuns aos quatro serviços: Kotlin/Spring Boot, JDK 17, JaCoCo e o gate de 80% de linhas.
plugins {
	id("org.jetbrains.kotlin.jvm")
	id("org.jetbrains.kotlin.plugin.spring")
	id("org.springframework.boot")
	id("io.spring.dependency-management")
	jacoco
}

group = "com.fiapx"
version = "0.0.1"

val libs = the<VersionCatalogsExtension>().named("libs")

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(17)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	"implementation"(libs.findLibrary("spring-boot-starter-web").get())
	"implementation"(libs.findLibrary("spring-boot-starter-actuator").get())
	"implementation"(libs.findLibrary("micrometer-registry-prometheus").get())
	// Jackson 3 (tools.jackson) é o que o Spring MVC usa no Boot 4.
	"implementation"(libs.findLibrary("jackson-module-kotlin").get())
	"implementation"(libs.findLibrary("kotlin-reflect").get())

	"testImplementation"(libs.findLibrary("spring-boot-starter-test").get())
	"testImplementation"(libs.findLibrary("kotlin-test-junit5").get())
	"testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict", "-Xemit-jvm-type-annotations")
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
	// Os testes leem os artefatos canônicos do repositório (definições do RabbitMQ, contratos de evento).
	systemProperty("fiapx.repo-root", rootProject.projectDir.absolutePath)
	finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
	dependsOn(tasks.test)
	classDirectories.setFrom(
		sourceSets.main.get().output.classesDirs.asFileTree.matching { exclude(CoverageExclusions.jacocoClasses) },
	)
	reports {
		xml.required.set(true)
		html.required.set(true)
	}
}

tasks.jacocoTestCoverageVerification {
	dependsOn(tasks.test)
	classDirectories.setFrom(
		sourceSets.main.get().output.classesDirs.asFileTree.matching { exclude(CoverageExclusions.jacocoClasses) },
	)
	violationRules {
		rule {
			// O serviço inteiro, não por pacote.
			element = "BUNDLE"
			limit {
				counter = "LINE"
				value = "COVEREDRATIO"
				minimum = "0.80".toBigDecimal()
			}
		}
	}
}

tasks.check {
	dependsOn(tasks.jacocoTestReport, tasks.jacocoTestCoverageVerification)
}
