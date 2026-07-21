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

tasks.register<JavaExec>("benchmarkFsync") {
    group = "benchmark"
    description = "Measures fsync-every-write vs no-fsync append throughput"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.ahmetsirim.durablekv.FsyncBenchmarkKt")
}

tasks.register<JavaExec>("benchmarkGroupCommit") {
    group = "benchmark"
    description = "Measures group commit throughput and latency across writer counts"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("io.github.ahmetsirim.durablekv.GroupCommitBenchmarkKt")
}
