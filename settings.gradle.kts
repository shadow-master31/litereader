pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // MuPDF's own repository (used by :ext-mupdf)
        maven("https://maven.ghostscript.com")
    }
}

rootProject.name = "LiteReader"
include(":app", ":api", ":ext-docx", ":ext-mupdf")
