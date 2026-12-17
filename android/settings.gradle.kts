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
rootProject.name = "DeskPanel"
include(":app")
include(":ambient") // standalone Ambient voice app (CVF #1195)
include(":ambient-bench") // offline wake benchmark on the desktop: same WakeStream/WakeVerifier code
include(":carry") // local phone operator: resident Sico-GUI + whisper, direct accessibility commands
