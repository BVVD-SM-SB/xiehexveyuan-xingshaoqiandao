plugins {
    kotlin("jvm")
    `java-library`
}

layout.buildDirectory.set(file("${System.getProperty("java.io.tmpdir")}/night-patrol/core-protocol"))

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core-domain"))
    api("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.json:json:20240303")

    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}

tasks.test {
    useJUnitPlatform()
    jvmArgs("-Dfile.encoding=UTF-8", "-Dsun.jnu.encoding=UTF-8")
}
