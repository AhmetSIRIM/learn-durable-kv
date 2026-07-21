plugins {
    kotlin("jvm") version "2.4.10"
    application
}

application {
    mainClass.set("io.github.ahmetsirim.durablekv.MainKt")
}

group = "io.github.ahmetsirim"
version = "1.0-SNAPSHOT"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testImplementation("io.kotest:kotest-assertions-core:6.2.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(17)
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}
