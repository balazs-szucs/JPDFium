plugins {
    id("jpdfium.library-conventions")
}

// The module has no descriptor because it is compiled against Spring's
// automatic modules, so give the jar a stable module name for the module path.
tasks.named<Jar>("jar") {
    manifest {
        attributes["Automatic-Module-Name"] = "stirling.software.jpdfium.spring"
    }
}

publishing {
    publications {
        getByName<MavenPublication>("mavenJava") {
            pom {
                name.set("JPDFium Spring Boot auto-configuration")
                description.set("Spring Boot auto-configuration, health, lifecycle, and metrics for JPDFium")
            }
        }
    }
}

dependencies {
    api(project(":jpdfium"))
    // Consumers choose their own Spring Boot, Actuator/health, Micrometer, and
    // JSpecify versions; keep every integration dependency optional.
    compileOnly(libs.spring.boot.autoconfigure)
    compileOnly(libs.spring.boot.health)
    compileOnly(libs.micrometer.core)
    compileOnly(libs.jspecify)
    // Spring Boot's Health type is annotated with Jackson 2's @JsonInclude; javac
    // needs the annotation on the classpath to read the classfile without warnings.
    compileOnly("com.fasterxml.jackson.core:jackson-annotations:2.21")

    testImplementation(libs.spring.boot.autoconfigure)
    testImplementation(libs.spring.boot.health)
    testImplementation(libs.spring.boot.test)
    testImplementation(libs.micrometer.core)
    testImplementation(libs.jspecify)
    testImplementation("com.fasterxml.jackson.core:jackson-annotations:2.21")
    // spring-boot-test's AssertableApplicationContext extends AssertJ's
    // AssertProvider without declaring AssertJ transitively. Soft assertions
    // are unused here, so byte-buddy is not needed at test runtime.
    testImplementation("org.assertj:assertj-core:3.27.7") {
        exclude(group = "net.bytebuddy", module = "byte-buddy")
    }
}
