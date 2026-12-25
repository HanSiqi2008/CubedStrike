plugins {
    `java-library`
}

group = rootProject.group
version = rootProject.version

base {
    archivesName.set("CubedStrike-API")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
}

tasks.test {
    useJUnitPlatform()
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-Xlint:all")
}

tasks.jar {
    manifest {
        attributes["Implementation-Title"] = "CubedStrike API"
        attributes["Implementation-Version"] = project.version
        attributes["Implementation-License"] = "GPL-3.0-only"
    }
    from(rootProject.file("LICENSE")) {
        into("META-INF")
    }
}
