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
        maven("https://jitpack.io") {
            content { includeGroup("com.github.mik3y") }
        }
    }
}

rootProject.name = "FieldTick"

include(":core:model")
include(":core:protocol")
include(":core:detector")
include(":core:detector-testkit")
include(":core:detector-radiacode")
include(":core:detector-scinticore")
include(":core:detector-raysid")
include(":core:detector-atom")
include(":core:detector-kc761")
include(":core:detector-bgeigie")
include(":core:detector-multigeiger")
include(":core:detector-radpro")
include(":core:detector-gqgmc")
include(":core:detector-linegeiger")
include(":core:detector-lan")
include(":core:detector-opengamma")
include(":core:detector-shproto")
include(":core:signal")
include(":core:alarms")
include(":core:export")
include(":core:designsystem")
include(":core:audiologic")
include(":core:audiopulse")
include(":core:audiopulse-android")
include(":core:audio")
include(":core:data")
include(":core:location")
include(":feature:map")
include(":feature:live")
include(":feature:spectrum")
include(":feature:sessions")
include(":feature:settings")
include(":feature:community")
include(":feature:community-testkit")
include(":feature:zhava")
include(":feature:safecast")
include(":feature:detectorinfo")
include(":feature:audiopulse")
include(":feature:importer")
include(":feature:linegeiger")
include(":core:drive")
include(":core:integration-schema")
include(":core:integration-mqtt")
include(":core:wearbridge")
include(":tools:screenshot-kit")
include(":tools:readme-composer")
include(":tools:readme-detectors")
include(":app")
include(":wear")
