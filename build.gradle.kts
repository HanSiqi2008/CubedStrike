plugins {
    java
}

group = "org.cubedstrike"
version = "0.1.0"

val localSpongeApi = file("../Sponge-12.0.4-SNAPSHOT/SpongeAPI/build/libs/spongeapi-12.1.0-SNAPSHOT.jar")
val localPlatform = file("../run-test-server/mods/spongeneo-1.21.1-21.1.211-12.0.4-RC0-universal.jar")
// MultiWorldPlatform is vendored in libs/ for public builds. Local developers can
// override it with -PmwpJar=<path> without editing this file.
val multiWorldJar = (findProperty("mwpJar") as String?)?.let { file(it) }
    ?: file("libs/MultiWorldPlatform-1.0.0.jar")
val localNightConfigCore = file("../run-test-server/libraries/com/electronwill/night-config/core/3.8.3/core-3.8.3.jar")
val localNightConfigToml = file("../run-test-server/libraries/com/electronwill/night-config/toml/3.8.3/toml-3.8.3.jar")
val serverLibraries = fileTree("../run-test-server/libraries") {
    include("**/*.jar")
}
val serverMods = fileTree("../run-test-server/mods") {
    include("*.jar")
}
val log4jApi = fileTree("../run-test-server/libraries/org/apache/logging/log4j") {
    include("log4j-api/*/*.jar")
}
val log4jCore = fileTree("../run-test-server/libraries/org/apache/logging/log4j") {
    include("log4j-core/*/*.jar")
}

repositories {
    mavenCentral()
    maven("https://repo.spongepowered.org/repository/maven-public/")
}

dependencies {
    implementation(project(":api"))
    if (localSpongeApi.exists()) {
        compileOnly(files(localSpongeApi))
        testImplementation(files(localSpongeApi))
    } else {
        compileOnly("org.spongepowered:spongeapi:12.0.0")
        testImplementation("org.spongepowered:spongeapi:12.0.0")
    }
    if (localPlatform.exists()) {
        compileOnly(files(localPlatform))
    }
    if (!multiWorldJar.exists()) {
        throw GradleException("MultiWorldPlatform compile dependency is missing: "
            + multiWorldJar
            + " (place libs/MultiWorldPlatform-1.0.0.jar or pass -PmwpJar=<path>)")
    }
    compileOnly(files(multiWorldJar))
    // The prepared test server contains the transitive API and plugin SPI
    // libraries. This keeps local verification fully offline.
    compileOnly(serverLibraries)
    compileOnly(serverMods)
    if (localNightConfigCore.exists() && localNightConfigToml.exists()) {
        compileOnly(files(localNightConfigCore, localNightConfigToml))
    } else {
        compileOnly("com.electronwill.night-config:core:3.8.3")
        compileOnly("com.electronwill.night-config:toml:3.8.3")
    }
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    if (!log4jApi.isEmpty) {
        // Local test server supplies Log4j; keeps workspace builds offline.
        testImplementation(log4jApi)
        testRuntimeOnly(log4jCore)
    } else {
        testImplementation("org.apache.logging.log4j:log4j-api:2.22.1")
        testRuntimeOnly("org.apache.logging.log4j:log4j-core:2.22.1")
    }
    testRuntimeOnly(serverLibraries)
    testRuntimeOnly(serverMods)
    if (localNightConfigCore.exists() && localNightConfigToml.exists()) {
        testRuntimeOnly(files(localNightConfigCore, localNightConfigToml))
    } else {
        // compileOnly dependencies do not reach the test runtime classpath.
        testRuntimeOnly("com.electronwill.night-config:core:3.8.3")
        testRuntimeOnly("com.electronwill.night-config:toml:3.8.3")
    }
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-Xlint:all")
}

tasks.processResources {
    expand("apiVersion" to "12.0.0")
}

tasks.jar {
    dependsOn(":api:classes")
    archiveFileName.set("CubedStrike-${project.version}.jar")
    manifest {
        attributes["Implementation-Title"] = "CubedStrike"
        attributes["Implementation-Version"] = project.version
        attributes["Implementation-License"] = "GPL-3.0-only"
    }
    from(project(":api").extensions.getByType<SourceSetContainer>().named("main").get().output)
    from("LICENSE") {
        into("META-INF")
    }
}

tasks.test {
    useJUnitPlatform()
}
