plugins {
    java
    id("net.neoforged.moddev") version "2.0.151"
}

group = rootProject.group
version = rootProject.version

val modId = "cubedstrike_bot"
val modName = "CubedStrike Bot"
val minecraftVersion = "1.21.1"
val neoVersion = "21.1.259"

base {
    archivesName.set("CubedStrike-Bot")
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
    testImplementation(project(":api"))
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation(platform("org.junit:junit-bom:5.10.2"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-Xlint:all")
}

tasks.test {
    useJUnitPlatform()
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
