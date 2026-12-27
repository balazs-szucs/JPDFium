import jpdfium.configureJpdfiumPom
import jpdfium.configureJpdfiumRepositories
import jpdfium.configureJpdfiumSigning

plugins {
    `java-platform`
    `maven-publish`
    signing
}

val nativeBinaryPattern = Regex(""".*\.(so|dylib|dll)(\..*)?$""")

// Experimental FreeBSD artifacts are only published when their staged
// binaries exist under native/dist. The release workflow flattens artifacts
// directly into those platform directories. The Gradle property lets callers
// override detection explicitly (e.g. -Pjpdfium.includeFreebsdNatives=false).
fun includePlatformNatives(propertyName: String, platform: String): Boolean =
    providers.gradleProperty(propertyName)
        .map { it.toBoolean() }
        .orElse(providers.provider {
            rootProject.file("native/dist/$platform").let { dir ->
                dir.isDirectory &&
                    dir.listFiles()?.any { it.isFile && nativeBinaryPattern.matches(it.name) } == true
            }
        })
        .get()

dependencies {
    constraints {
        api(project(":jpdfium"))
        api(project(":jpdfium-fonts"))
        api(project(":jpdfium-spring"))
        api(project(":jpdfium-vips"))
        api(project(":jpdfium-natives:jpdfium-natives-linux-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-linux-arm64"))
        api(project(":jpdfium-natives:jpdfium-natives-linux-musl-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-linux-musl-arm64"))
        api(project(":jpdfium-natives:jpdfium-natives-darwin-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-darwin-arm64"))
        api(project(":jpdfium-natives:jpdfium-natives-windows-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-windows-arm64"))
        if (includePlatformNatives("jpdfium.includeFreebsdNatives", "freebsd-x64")) {
            api(project(":jpdfium-natives:jpdfium-natives-freebsd-x64"))
        }
        api(project(":jpdfium-natives:jpdfium-natives-vips-linux-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-vips-linux-arm64"))
        api(project(":jpdfium-natives:jpdfium-natives-vips-darwin-x64"))
        api(project(":jpdfium-natives:jpdfium-natives-vips-darwin-arm64"))
        if (includePlatformNatives("jpdfium.includeVipsFreebsdNatives", "vips-freebsd-x64")) {
            api(project(":jpdfium-natives:jpdfium-natives-vips-freebsd-x64"))
        }
        if (rootProject.extra["windowsVipsPin"] as Boolean) {
            api(project(":jpdfium-natives:jpdfium-natives-vips-windows-x64"))
            api(project(":jpdfium-natives:jpdfium-natives-vips-windows-arm64"))
        }
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenBom") {
            from(components["javaPlatform"])

            pom {
                configureJpdfiumPom(
                    artifactName = "JPDFium BOM",
                    artifactDescription = "Bill of Materials for JPDFium modules",
                )
            }
        }
    }
    configureJpdfiumRepositories(project)
}

val mavenBomPublication = publishing.publications["mavenBom"] as MavenPublication
signing {
    configureJpdfiumSigning(mavenBomPublication)
}
