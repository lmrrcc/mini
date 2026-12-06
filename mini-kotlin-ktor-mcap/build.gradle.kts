plugins {
    kotlin("jvm") version "2.4.21"
    jacoco
    application
}
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
layout.buildDirectory.set(file(providers.gradleProperty("testItBuildDir").getOrElse("build")))
val integrationTest by sourceSets.creating
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
integrationTest.compileClasspath += sourceSets.main.get().output
integrationTest.runtimeClasspath += sourceSets.main.get().output

dependencies {
    implementation(kotlin("reflect"))
    implementation("org.postgresql:postgresql:42.7.8")
    implementation("com.zaxxer:HikariCP:7.0.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation("org.junit.jupiter:junit-jupiter:5.13.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    implementation("io.ktor:ktor-server-core-jvm:3.6.0")
    implementation("io.ktor:ktor-server-netty-jvm:3.6.0")
    implementation("ch.qos.logback:logback-classic:1.5.20")
    testImplementation("io.ktor:ktor-server-test-host-jvm:3.6.0")
}
tasks.test { useJUnitPlatform(); finalizedBy(tasks.jacocoTestReport) }
val integrationTestTask = tasks.register<Test>("integrationTest") {
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
}
jacoco { toolVersion = "0.8.14" }
tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports { xml.required.set(true); html.required.set(true) }
}
tasks.register<JacocoReport>("jacocoIntegrationTestReport") {
    dependsOn(integrationTestTask)
    executionData(integrationTestTask)
    sourceSets(sourceSets.main.get())
    reports { xml.required.set(true) }
}
dependencyLocking { lockAllConfigurations() }
application { mainClass.set("mini.prices.ApplicationKt") }
