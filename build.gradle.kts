plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "tw527e"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
}

val velocityVersion = "4.3.1"

dependencies {
    // Velocity 本身已內建 Adventure、MiniMessage、Gson、Configurate，因此只在編譯期使用
    compileOnly("com.velocitypowered:velocity-api:$velocityVersion")
    annotationProcessor("com.velocitypowered:velocity-api:$velocityVersion")

    testImplementation("com.velocitypowered:velocity-api:$velocityVersion")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release = 25
}

tasks.test {
    useJUnitPlatform()
}

tasks.shadowJar {
    archiveClassifier = ""
    // 之後加入的第三方函式庫（HikariCP、MariaDB Connector/J）一律 relocate，避免和其他插件衝突
    val base = "tw527e.termsgate.libs"
    relocate("com.zaxxer.hikari", "$base.hikari")
    relocate("org.mariadb.jdbc", "$base.mariadb")
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
