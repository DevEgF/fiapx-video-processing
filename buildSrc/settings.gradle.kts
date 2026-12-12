// O buildSrc lê o mesmo catálogo de versões do restante do build.
dependencyResolutionManagement {
	versionCatalogs {
		create("libs") {
			from(files("../gradle/libs.versions.toml"))
		}
	}
}
