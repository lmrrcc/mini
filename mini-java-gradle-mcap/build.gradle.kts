plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.1.1"
}
repositories { mavenCentral() }
java { toolchain { languageVersion.set(JavaLanguageVersion.of(25)) } }
layout.buildDirectory.set(file(providers.gradleProperty("testItBuildDir").getOrElse("build")))
val integrationTest by sourceSets.creating
configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
integrationTest.compileClasspath += sourceSets.main.get().output
integrationTest.runtimeClasspath += sourceSets.main.get().output

dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.postgresql:postgresql")
    implementation("com.zaxxer:HikariCP")
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:4.1.1"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.test { useJUnitPlatform(); finalizedBy(tasks.jacocoTestReport) }
val integrationTestTask = tasks.register<Test>("integrationTest") {
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
}
jacoco { toolVersion = "0.8.15" }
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
