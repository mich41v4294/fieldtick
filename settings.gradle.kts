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
include(":core:audiologic")
include(":core:audio")
include(":core:data")
include(":core:location")
include(":feature:map")
include(":feature:live")
include(":feature:spectrum")
include(":feature:sessions")
include(":feature:settings")
include(":feature:zhava")
include(":core:drive")
include(":core:wearbridge")
include(":app")
include(":wear")
