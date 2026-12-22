plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "dev.local.sunwindowdemo"
    compileSdkVersion("android-37.0")
    defaultConfig {
        // Preserve Demo8.2 data, permissions, LSPosed scope and runtime identity.
        applicationId = "dev.nativecomplements.module"
        minSdk = 34
        targetSdk = 37
        versionCode = 399
        versionName = "0.13.30"
    }
    flavorDimensions += "product"
    productFlavors {
        create("full") {
            dimension = "product"
            proguardFile("proguard-rules.pro")
        }
    }
    signingConfigs {
        create("demoUpdate") {
            storeFile = rootProject.file(".local/demo.keystore")
            storePassword = "android"
            keyAlias = "demo"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("release") {
            // Experimental R8 build: preserve module semantics, optimize dependencies only.
            isMinifyEnabled = true
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("demoUpdate")
        }
        getByName("debug") { signingConfig = signingConfigs.getByName("demoUpdate") }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging.resources {
        excludes.removeAll(setOf("META-INF/LICENSE", "META-INF/NOTICE", "/META-INF/LICENSE", "/META-INF/NOTICE"))
        merges += setOf("META-INF/LICENSE", "META-INF/NOTICE")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "2g"
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            it.systemProperty("nativecomplements.screenshots", rootProject.file("verification/screenshots").absolutePath)
        }
    }
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
dependencies {
    implementation(project(":window-runtime"))
    implementation(project(":background-runtime"))
    implementation(project(":audio-runtime"))
    implementation(project(":feature-runtime"))
    compileOnly(files("libs/libxposed-api-101.0.1.jar"))
    // Hidden framework classes used only in system_server (source: libs/hidden-stubs-src).
    compileOnly(files("libs/hidden-stubs.jar"))
    testImplementation(files("libs/libxposed-api-101.0.1.jar"))
    implementation(platform("androidx.compose:compose-bom:2025.10.01"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    // Pin the first release with Expressive menus; keep the existing Compose BOM.
    implementation("androidx.compose.material3:material3:1.5.0-alpha09")
    implementation("androidx.compose.material:material-icons-core:1.7.8")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Check Gradle's resolved graph, including transitive api leaks and variant-specific dependencies.
val verifyFeatureBoundaries by tasks.registering {
    group = "verification"
    val expected = setOf(":window-runtime", ":audio-runtime", ":background-runtime", ":feature-runtime",
        ":foundation", ":contracts")
    val cores = expected.filter { it.endsWith("-runtime") }.map { it.replace("-runtime", "-core") }
    for (variant in listOf("fullDebug", "fullRelease")) {
        for (usage in listOf("Compile", "Runtime")) {
            val name = "$variant${usage}Classpath"
            val components = configurations.named(name).flatMap { it.incoming.resolutionResult.rootComponent }
            doLast {
                val found = mutableSetOf<String>()
                fun visit(node: org.gradle.api.artifacts.result.ResolvedComponentResult) {
                    val id = node.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier ?: return
                    if (!found.add(id.projectPath)) return
                    val dependencies = node.dependencies
                        .filterIsInstance<org.gradle.api.artifacts.result.ResolvedDependencyResult>()
                        .map { it.selected }
                    val direct = dependencies.mapNotNull {
                        (it.id as? org.gradle.api.artifacts.component.ProjectComponentIdentifier)?.projectPath
                    }.toSet()
                    val allowed = when (val path = id.projectPath) {
                        ":app" -> expected.filter { it.endsWith("-runtime") }.toSet()
                        ":foundation" -> emptySet()
                        ":contracts" -> setOf(":foundation")
                        in cores -> setOf(":contracts")
                        else -> {
                            check(path in expected && path.endsWith("-runtime")) { "$name: unexpected $path" }
                            if (usage == "Compile") setOf(":contracts")
                            else setOf(":contracts", path.replace("-runtime", "-core"))
                        }
                    }
                    check(direct == allowed) { "$name: ${id.projectPath} expected $allowed, got $direct" }
                    dependencies.forEach { visit(it) }
                }
                visit(components.get())
                found.remove(":app")
                val required = if (usage == "Compile") expected else expected + cores
                check(found == required) { "$name: expected $required, got $found" }
                logger.lifecycle("$name: ${found.sorted()}")
            }
        }
    }
}
tasks.named("check") { dependsOn(verifyFeatureBoundaries) }
