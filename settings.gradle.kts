pluginManagement {
    repositories {
        google()
        // Google's mirror of Maven Central first: Maven Central answers CI runners with "429 Too Many Requests" when many
        // parallel jobs resolve at once. Same artifacts (checksums unchanged); mavenCentral() stays as the fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Google's mirror of Maven Central first: Maven Central answers CI runners with "429 Too Many Requests" when many
        // parallel jobs resolve at once. Same artifacts (checksums unchanged); mavenCentral() stays as the fallback.
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.mik3y")
            }
        }
    }
}

rootProject.name = "FieldTick"

include(":core:lang")
include(":core:codec")
include(":core:json")
include(":core:geo")
include(":core:model")
include(":core:appinfo")
include(":core:net")
include(":core:terrain")
include(":core:geosearch")
include(":core:protocol")
include(":core:detector")
include(":core:detector-testkit")
include(":core:capture")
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
include(":core:prefs")
include(":core:data")
include(":core:android")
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
include(":feature:bfs")
include(":feature:detectorinfo")
include(":feature:audiopulse")
include(":feature:importer")
include(":feature:linegeiger")
include(":feature:group")
include(":core:drive")
include(":core:drive-api")
include(":core:integration-schema")
include(":core:integration-mqtt")
include(":core:wearbridge")
include(":core:brother")
include(":core:car")
include(":core:qr")
include(":core:spake2")
include(":core:group")
include(":core:group-transport-nearby")
include(":core:group-transport-lan")
include(":core:adb")
include(":core:fuzz")
include(":tools:lint-rules")
include(":tools:screenshot-kit")
include(":tools:readme-composer")
include(":tools:readme-detectors")
include(":tools:capture-to-driver")
include(":app")
include(":wear")
// Watch Face Format watch faces (resource-only APKs, flavours analog + digital).
include(":wear-watchface")
