plugins { id("com.android.application") }
val isolatedWindowFixture = providers.gradleProperty("isolatedAnubisWindowFixture").orNull == "true"
if (isolatedWindowFixture) gradle.taskGraph.whenReady {
    require(allTasks.none { it.project == project && it.name.contains("release", ignoreCase = true) }) {
        "The Anubis window fixture is debug-only"
    }
}
android {
    namespace = "org.mcrf.anubis"
    compileSdk = 37
    buildTypes.named("release") {
        isMinifyEnabled = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
    }
    buildFeatures {
        buildConfig = true
        resValues = true
    }
    defaultConfig {
        applicationId = "org.mcrf.anubis"
        val host = if (isolatedWindowFixture) "org.mcrf.client.swglivefixture" else "org.mcrf.client"
        buildConfigField("String", "ANUBIS_HOST", "\"$host\"")
        manifestPlaceholders["anubisHost"] = host
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }
    if (isolatedWindowFixture) buildTypes.named("debug") {
        applicationIdSuffix = ".swgfixture"
        resValue("string", "anubis_application_label", "MCRF · Anubis стенд")
    }
}

// The standalone service is Java-only.
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlin", module = "kotlin-stdlib")
}
