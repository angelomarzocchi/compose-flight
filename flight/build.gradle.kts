import com.android.build.api.artifact.ScopedArtifact
import com.android.build.api.variant.ScopedArtifacts
import kotlinx.validation.KotlinApiBuildTask
import kotlinx.validation.KotlinApiCompareTask

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.binary.compatibility.validator)
    `maven-publish`
}

android {
    namespace = "io.github.angelomarzocchi.flight"
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    explicitApi()
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.ui)
    api(libs.androidx.navigation3.runtime)
    api(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.runtime.compose)

    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = project.group.toString()
            artifactId = "flight"
            version = project.version.toString()
            afterEvaluate { from(components["release"]) }
            pom {
                name.set("Flight")
                description.set("Interruptible shared-element flights and spring-driven page presence for Jetpack Compose and Navigation 3.")
                url.set("https://github.com/angelomarzocchi/compose-flight")
                licenses {
                    license {
                        name.set("The Apache License, Version 2.0")
                        url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                    }
                }
                developers {
                    developer {
                        id.set("angelomarzocchi")
                        url.set("https://github.com/angelomarzocchi")
                    }
                }
                scm {
                    url.set("https://github.com/angelomarzocchi/compose-flight")
                }
            }
        }
    }
}

// The public API, written down in api/flight.api: `apiCheck` fails when it changes without the file,
// `apiDump` writes the file again. The validator's own set-up looks for the Kotlin Android plugin, which
// AGP 9 does without, so its tasks are given the release classes here.
val validatorRuntime: Configuration by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    validatorRuntime(libs.kotlin.metadata.jvm)
    validatorRuntime(libs.asm)
    validatorRuntime(libs.asm.tree)
}

val apiFile = layout.projectDirectory.file("api/flight.api")
val apiBuild = tasks.register<KotlinApiBuildTask>("apiBuild") {
    outputApiFile.set(layout.buildDirectory.file("api/flight.api"))
    runtimeClasspath.from(validatorRuntime)
    // Where Compose keeps a file's lambdas: public to the JVM, nobody's to call.
    ignoredClasses.add("io.github.angelomarzocchi.flight.ComposableSingletons\$FlightNavDisplayKt")
}
val apiDump = tasks.register<Copy>("apiDump") {
    group = "verification"
    description = "Writes the public API to api/flight.api."
    from(apiBuild)
    into(apiFile.asFile.parentFile)
}
val apiCheck = tasks.register<KotlinApiCompareTask>("apiCheck") {
    group = "verification"
    description = "Fails when the public API is not the one in api/flight.api."
    projectApiFile.set(apiFile)
    generatedApiFile.set(apiBuild.flatMap { it.outputApiFile })
    mustRunAfter(apiDump)
}
tasks.named("check") { dependsOn(apiCheck) }

androidComponents {
    onVariants(selector().withName("release")) { variant ->
        val classes = tasks.register<ReleaseClasses>("apiClasses")
        variant.artifacts.forScope(ScopedArtifacts.Scope.PROJECT).use(classes)
            .toGet(ScopedArtifact.CLASSES, ReleaseClasses::jars, ReleaseClasses::directories)
        apiBuild.configure { inputClassesDirs.from(classes.flatMap { it.directories }) }
    }
}

/** Holds the release variant's classes, for a task that takes them as plain files. */
abstract class ReleaseClasses : DefaultTask() {
    @get:Internal
    abstract val jars: ListProperty<RegularFile>

    @get:Internal
    abstract val directories: ListProperty<Directory>
}
