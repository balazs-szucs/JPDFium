plugins {
    id("jpdfium.library-conventions")
}

dependencies {
    api(project(":jpdfium"))
}

tasks.named<Jar>("jar") {
    manifest {
        attributes["Automatic-Module-Name"] = "stirling.software.jpdfium.icc"
    }
}

publishing {
    publications {
        getByName<MavenPublication>("mavenJava") {
            pom {
                name.set("JPDFium ICC profiles")
                description.set("Optional ICC profile discovery and open fallback profiles for JPDFium")
            }
        }
    }
}
