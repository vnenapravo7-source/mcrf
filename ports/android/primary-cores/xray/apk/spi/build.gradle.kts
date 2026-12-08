plugins { `java-library` }

val sourceRoot = rootProject.file(
    "../../../../../work/steer-android-port/android-vpn/module-contract/src/main/java"
)
sourceSets.getByName("main").java {
    setSrcDirs(listOf(sourceRoot))
    setIncludes(setOf("org/mcrf/engine/spi/v1/Engine.java", "org/mcrf/engine/spi/v1/Platform.java"))
}
tasks.withType<JavaCompile>().configureEach { options.release.set(8) }
