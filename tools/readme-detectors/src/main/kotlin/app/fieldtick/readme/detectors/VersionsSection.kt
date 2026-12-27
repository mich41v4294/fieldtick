package app.fieldtick.readme.detectors

private const val SETUP_ACTION = ".github/actions/setup-build/action.yml"

/** Build requirements, read from the files that actually decide them. */
internal data class BuildVersions(
    val jdk: String,
    val platform: String,
    val buildTools: String,
    val gradle: String,
    val agp: String,
    val kotlin: String,
    val compileSdk: String,
    val phoneMin: String,
    val phoneTarget: String,
    val watchMin: String,
    val watchTarget: String,
)

internal fun readBuildVersions(ctx: DocsContext): BuildVersions {
    fun one(text: String, regex: Regex, what: String, file: String): String =
        regex.find(text)?.groupValues?.get(1) ?: error("$file: cannot find $what")

    val action = ctx.text(SETUP_ACTION)
    val jdk = one(action, Regex("""java-version:\s*"?(\d+)"?"""), "java-version", SETUP_ACTION)
    val install = Regex(""""platforms;android-([\d.]+)" "build-tools;([\d.]+)"""").find(action)
        ?: error("$SETUP_ACTION: cannot find the sdkmanager packages")
    val platform = install.groupValues[1]
    val buildTools = install.groupValues[2]
    val key = Regex("""key:\s*android-sdk-.*?-platforms-([\d.]+)-build-tools-([\d.]+)""").find(action)
        ?: error("$SETUP_ACTION: cannot find the SDK cache key")
    require(key.groupValues[1] == platform && key.groupValues[2] == buildTools) {
        "$SETUP_ACTION: sdkmanager packages ($platform / $buildTools) disagree with the cache key (${key.groupValues[1]} / ${key.groupValues[2]})"
    }

    val app = ctx.text("app/build.gradle.kts")
    val wear = ctx.text("wear/build.gradle.kts")
    val compile = Regex("""compileSdk\s*\{\s*version\s*=\s*release\((\d+)\)\s*\{\s*minorApiLevel\s*=\s*(\d+)""").find(app)
        ?: error("app/build.gradle.kts: cannot find compileSdk")
    val compileSdk = "${compile.groupValues[1]}.${compile.groupValues[2]}"
    require(compileSdk == platform) { "compileSdk $compileSdk (app/build.gradle.kts) differs from the SDK platform $platform in $SETUP_ACTION" }
    val wearCompile = Regex("""compileSdk\s*\{\s*version\s*=\s*release\((\d+)\)\s*\{\s*minorApiLevel\s*=\s*(\d+)""").find(wear)
    require(wearCompile?.let { "${it.groupValues[1]}.${it.groupValues[2]}" } == compileSdk) { "wear compileSdk differs from the phone's" }

    val toml = ctx.text("gradle/libs.versions.toml")
    val wrapper = ctx.text("gradle/wrapper/gradle-wrapper.properties")
    return BuildVersions(
        jdk = jdk,
        platform = platform,
        buildTools = buildTools,
        gradle = one(wrapper, Regex("""gradle-([\d.]+)-bin\.zip"""), "Gradle version", "gradle-wrapper.properties"),
        agp = one(toml, Regex("""(?m)^agp\s*=\s*"([^"]+)""""), "agp", "libs.versions.toml"),
        kotlin = one(toml, Regex("""(?m)^kotlin\s*=\s*"([^"]+)""""), "kotlin", "libs.versions.toml"),
        compileSdk = compileSdk,
        phoneMin = one(app, Regex("""minSdk\s*=\s*(\d+)"""), "minSdk", "app/build.gradle.kts"),
        phoneTarget = one(app, Regex("""targetSdk\s*=\s*(\d+)"""), "targetSdk", "app/build.gradle.kts"),
        watchMin = one(wear, Regex("""minSdk\s*=\s*(\d+)"""), "minSdk", "wear/build.gradle.kts"),
        watchTarget = one(wear, Regex("""targetSdk\s*=\s*(\d+)"""), "targetSdk", "wear/build.gradle.kts"),
    )
}

/** The "Requirements" bullet list of README.md and CONTRIBUTING.md. */
internal object BuildRequirementsSection : Section {
    override val id = "build-requirements"
    override val files = listOf("README.md", "CONTRIBUTING.md")
    override fun render(ctx: DocsContext): String {
        val v = readBuildVersions(ctx)
        return buildString {
            append("- JDK ${v.jdk} (Temurin in CI)\n")
            append("- Android SDK with platform `android-${v.platform}` and build tools ${v.buildTools}\n")
            append("- Gradle ${v.gradle} (use the wrapper), Android Gradle Plugin ${v.agp}, Kotlin ${v.kotlin}\n")
            append("- compileSdk ${v.compileSdk}; phone minSdk ${v.phoneMin}, targetSdk ${v.phoneTarget}; watch minSdk ${v.watchMin}, targetSdk ${v.watchTarget}\n")
        }
    }
}
