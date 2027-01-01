plugins {
    id("io.micronaut.application") version "5.0.2"
//    id("com.gradleup.shadow") version "9.4.1"
//    id("io.micronaut.aot") version "5.0.2"
    id("com.diffplug.spotless") version "8.12.0"
}

version = "0.1"
group = "com.example"



repositories {
    mavenCentral()
}

dependencies {
    annotationProcessor("io.micronaut:micronaut-http-validation")
    annotationProcessor("io.micronaut.serde:micronaut-serde-processor")
    annotationProcessor("io.micronaut.langchain4j:micronaut-langchain4j-processor")
    annotationProcessor("io.micronaut.jsonschema:micronaut-json-schema-processor")
    implementation("io.micronaut.serde:micronaut-serde-jackson")
    implementation("io.micronaut.langchain4j:micronaut-langchain4j-core")
    implementation("io.micronaut.langchain4j:micronaut-langchain4j-ollama")
    implementation("io.micronaut.mcp:micronaut-mcp-server-java-sdk")
    implementation("io.micronaut.jsonschema:micronaut-json-schema-annotations")
    implementation("io.micronaut.jms:micronaut-jms-activemq-artemis")
    implementation("org.apache.artemis:artemis-jakarta-server:2.58.0")
    implementation("io.micronaut.sql:micronaut-jdbc-hikari")
    implementation("com.h2database:h2:2.6.260")
    implementation("dev.cel:cel:0.16.0")
    developmentOnly("io.micronaut.controlpanel:micronaut-control-panel-ui")
    developmentOnly("io.micronaut.controlpanel:micronaut-control-panel-management")
    developmentOnly("io.micronaut.controlpanel:micronaut-control-panel-datasource")
    implementation("org.apache.tinkerpop:tinkergraph-gremlin:3.8.3")
    implementation("org.apache.tinkerpop:gremlin-driver:3.8.3")
    implementation("io.micronaut:micronaut-http-client")
    runtimeOnly("ch.qos.logback:logback-classic")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}



application {
    mainClass = "com.example.Application"
}

java {
    sourceCompatibility = JavaVersion.toVersion("25")
    targetCompatibility = JavaVersion.toVersion("25")

    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }

}




graalvmNative.toolchainDetection = false
graalvmNative {
    binaries {
        all {
            buildArgs.add("-H:+SharedArenaSupport")
        }
    }
}




micronaut {
    runtime("netty")
    testRuntime("junit5")
    processing {
        incremental(true)
        annotations("com.example.*")
    }
//    aot {
//        // Please review carefully the optimizations enabled below
//        // Check https://micronaut-projects.github.io/micronaut-aot/latest/guide/ for more details
//        convertYamlToJava = false
//        precomputeOperations = false
//        cacheEnvironment = false
//        optimizeClassLoading = true
//        deduceEnvironment = false
//        optimizeNetty = true
//        replaceLogbackXml = true
//    }

}

tasks.named<io.micronaut.gradle.docker.MicronautDockerfile>("dockerfile") {

    baseImage = "eclipse-temurin:25-jre"
}







// https://docs.gradle.org/current/userguide/upgrading_major_version_9.html#test_task_fails_when_no_tests_are_discovered
tasks.withType<AbstractTestTask>().configureEach {
    failOnNoDiscoveredTests = false
}

// ./gradlew run launches all 3 distributed components (control, mcp-server, worker) as separate JVMs
tasks.named<JavaExec>("run") {
    mainClass.set("com.example.ClusterLauncher")
}

spotless {
    java {
        palantirJavaFormat()
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
    format("misc") {
        target("*.gradle.kts", "*.md", ".gitignore", "src/main/resources/*.properties")
        trimTrailingWhitespace()
        leadingTabsToSpaces(4)
        endWithNewline()
    }
}
