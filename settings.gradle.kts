pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "NativeComplements"
include(":app")
include(":foundation", ":contracts")
for (domain in listOf("feature", "window", "background", "audio")) {
    include(":$domain-core", ":$domain-runtime")
}
