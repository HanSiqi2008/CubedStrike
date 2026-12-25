plugins {
    java
    id("net.neoforged.moddev") version "2.0.151"
}

group = rootProject.group
version = rootProject.version

val modId = "cubedstrike_neoforge"
val modName = "CubedStrike NeoForge"
val minecraftVersion = "1.21.1"
val neoVersion = "21.1.268"

base {
    archivesName.set("CubedStrike-NeoForge")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

neoForge {
    version = neoVersion

    runs {
        create("server") {
            server()
            programArgument("--nogui")
        }
    }

    mods {
        create(modId) {
            sourceSet(sourceSets.main.get())
        }
    }
}

repositories {
    mavenCentral()
}

dependencies {
    compileOnly(project(":api"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-Xlint:all")
}

tasks.processResources {
    val replaceProperties = mapOf(
        "mod_id" to modId,
        "mod_name" to modName,
        "mod_version" to project.version.toString(),
        "minecraft_version" to minecraftVersion,
        "neo_version" to neoVersion,
    )
    inputs.properties(replaceProperties)
    filesMatching("META-INF/neoforge.mods.toml") {
        expand(replaceProperties)
    }
}

tasks.jar {
    manifest {
        attributes["Implementation-Title"] = modName
        attributes["Implementation-Version"] = project.version
        attributes["Implementation-License"] = "GPL-3.0-only"
    }
    from(rootProject.file("LICENSE")) {
        into("META-INF")
    }
}
