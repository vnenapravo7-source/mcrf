pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }

// Direct GradleWrapperMain/IDE invocations must obey the same budget as gradlew.bat.
if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
    check(gradle.gradleUserHomeDir.canonicalFile == file("D:/MCRF/Projects/MCRF/work/toolchains/gradle-home").canonicalFile) {
        "Use gradlew.bat or the shared D Gradle User Home (GRADLE_USER_HOME=D:/MCRF/Projects/MCRF/work/toolchains/gradle-home). Keep C dependencies read-only with GRADLE_RO_DEP_CACHE. Per-run/C writable Gradle caches are refused."
    }
    val guard = ProcessBuilder("python", "-B", file("storage_guard.py").absolutePath)
        .inheritIO().start()
    check(guard.waitFor() == 0) { "Android storage budget exceeded or preflight failed; build refused." }
}
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "MCRF"
include(":app", ":anubis-module")
include(":engines")
include(":primary-spi")
include(":primary-adapter")
if(providers.gradleProperty("p2DispatcherStage").isPresent){
    require(providers.gradleProperty("p2DispatcherCandidate").orNull=="true")
    include(":p2-route-dispatcher")
}
if (providers.gradleProperty("wgBackendStage").isPresent) include(":wg-module")
// Common P1 acceptance only, never a default app/release dependency.
if (providers.gradleProperty("p1OwnerFixture").orNull == "true") include(":p1-owner-probe", ":p1-owner-peer")
// Owned emulator-native protocol fixtures; never a main/release dependency.
if (providers.gradleProperty("protocolsOwnedFixture").orNull == "true") include(":protocols-owned-fixture")
