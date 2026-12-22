plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.20" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20" apply false
}

// Internal JVM libraries only. The Android host compiles against the runtime façades.
subprojects {
    if (name == "app") return@subprojects
    apply(plugin = "java-library")
    extensions.configure<JavaPluginExtension> {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    dependencies {
        "testImplementation"("junit:junit:4.13.2")
        when {
            name == "contracts" -> "api"(project(":foundation"))
            name.endsWith("-core") -> "implementation"(project(":contracts"))
            name.endsWith("-runtime") -> {
                "api"(project(":contracts"))
                "implementation"(project(":${name.removeSuffix("-runtime")}-core"))
            }
        }
    }
}
