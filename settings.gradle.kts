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
    }
}
rootProject.name = "needledrop"

include(":domain")
// -Pnd.android=false builds only the pure-Kotlin modules (no Android SDK needed).
if (providers.gradleProperty("nd.android").orNull != "false") {
    include(":app")
    include(":spike-dualoutput")
    project(":spike-dualoutput").projectDir = file("spike/dualoutput")
}
