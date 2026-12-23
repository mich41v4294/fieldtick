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

rootProject.name = "FieldTick"

include(":core:model")
include(":core:protocol")
include(":core:signal")
include(":core:alarms")
include(":core:export")
include(":core:designsystem")
include(":core:audio")
include(":core:data")
include(":core:location")
include(":feature:map")
include(":core:wearbridge")
include(":app")
include(":wear")
