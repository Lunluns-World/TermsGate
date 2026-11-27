plugins {
    java
    id("com.gradleup.shadow") version "9.6.1"
}

group = "tw527e"
version = "0.1.0"

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/")
    maven("https://jitpack.io") {
        content { includeGroupByRegex("com\\.github\\.AkselGlyholt.*") }
    }
}

val velocityVersion = "4.3.1"

dependencies {
    // Velocity 本身已內建 Adventure、MiniMessage、Gson、Configurate，因此只在編譯期使用
    compileOnly("com.velocitypowered:velocity-api:$velocityVersion")
    annotationProcessor("com.velocitypowered:velocity-api:$velocityVersion")
    // velocity-limbo-handler 2.0 Developer API：由 VLH 本身提供，不可 shade
    compileOnly("com.github.AkselGlyholt.velocity-limbo-handler:velocity-limbo-handler-api:v2.0.0")

    // 需要打包進 jar 的函式庫（皆會 relocate）；SLF4J 由 Velocity 提供
    implementation("com.zaxxer:HikariCP:7.1.0") {
        exclude(group = "org.slf4j")
    }
    implementation("org.mariadb.jdbc:mariadb-java-client:3.5.11") {
        exclude(group = "com.github.waffle")
        exclude(group = "net.java.dev.jna")
    }

    testImplementation("com.velocitypowered:velocity-api:$velocityVersion")
    testImplementation("com.github.AkselGlyholt.velocity-limbo-handler:velocity-limbo-handler-api:v2.0.0")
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
    // 設定 TERMSGATE_TEST_DB（host:port）時才會執行 MariaDB 整合測試
    environment("TERMSGATE_TEST_DB", System.getenv("TERMSGATE_TEST_DB") ?: "")
}

tasks.shadowJar {
    archiveClassifier = ""
    // 之後加入的第三方函式庫（HikariCP、MariaDB Connector/J）一律 relocate，避免和其他插件衝突
    val base = "tw527e.termsgate.libs"
    relocate("com.zaxxer.hikari", "$base.hikari")
    relocate("org.mariadb.jdbc", "$base.mariadb")
    mergeServiceFiles()
    // 只打包這兩個函式庫本身
    dependencies {
        include(dependency("com.zaxxer:HikariCP"))
        include(dependency("org.mariadb.jdbc:mariadb-java-client"))
    }
    exclude("META-INF/maven/**", "META-INF/versions/*/module-info.class", "module-info.class")
}

tasks.jar {
    archiveClassifier = "plain"
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
