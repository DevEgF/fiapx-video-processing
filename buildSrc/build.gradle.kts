plugins {
	`kotlin-dsl`
}

repositories {
	gradlePluginPortal()
	mavenCentral()
}

// Os plugins usados pelo plugin de convenção entram pelas coordenadas do catálogo.
dependencies {
	implementation(libs.kotlin.gradle.plugin)
	implementation(libs.kotlin.allopen)
	implementation(libs.spring.boot.gradle.plugin)
	implementation(libs.spring.dependency.management.plugin)
}
