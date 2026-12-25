// The Android that Robolectric runs the tests on. Left to itself it downloads it while the tests run,
// at the first try or not at all, and a moment's refusal from Maven Central fails every test class. Here
// it is a dependency like the others: Gradle tries again, and CI keeps it in its cache.

val android = configurations.create("robolectricAndroid") {
    isCanBeConsumed = false
    isTransitive = false
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

dependencies {
    "robolectricAndroid"(libs.findLibrary("robolectric-android").get())
}

val robolectricAndroid = tasks.register<Sync>("robolectricAndroid") {
    from(android)
    into(layout.buildDirectory.dir("robolectric"))
}

tasks.withType<Test>().configureEach {
    val directory = layout.buildDirectory.dir("robolectric").get().asFile.path
    dependsOn(robolectricAndroid)
    inputs.files(android).withPropertyName("robolectricAndroid").withNormalizer(ClasspathNormalizer::class)
    jvmArgumentProviders.add(
        CommandLineArgumentProvider { listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=$directory") },
    )
}
