pluginManagement {
	repositories {
		gradlePluginPortal()
	}
}

// O nome do projeto deriva a chave do Sonar; cada serviço é um subprojeto em services/.
rootProject.name = "fiapx-video-processing"

include(
	":services:auth-service",
	":services:video-service",
	":services:processing-worker",
	":services:notification-service",
)
