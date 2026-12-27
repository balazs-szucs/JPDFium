package jpdfium

import org.gradle.api.Project
import org.gradle.api.publish.PublishingExtension
import org.gradle.api.publish.Publication
import org.gradle.api.publish.maven.MavenPom
import org.gradle.plugins.signing.SigningExtension

/** Configures the Maven Central Portal and GitHub Packages repositories. */
fun PublishingExtension.configureJpdfiumRepositories(project: Project) {
    repositories {
        maven {
            name = "centralPortal"
            val releasesUrl = project.uri("https://ossrh-staging-api.central.sonatype.com/service/local/staging/deploy/maven2/")
            val snapshotsUrl = project.uri("https://central.sonatype.com/repository/maven-snapshots/")
            url = if (project.version.toString().endsWith("SNAPSHOT")) snapshotsUrl else releasesUrl
            credentials {
                username = project.findProperty("centralPortalUsername")?.toString()
                    ?: project.findProperty("ossrhUsername")?.toString()
                    ?: System.getenv("CENTRAL_PORTAL_USERNAME")
                    ?: System.getenv("OSSRH_USERNAME") ?: ""
                password = project.findProperty("centralPortalPassword")?.toString()
                    ?: project.findProperty("ossrhPassword")?.toString()
                    ?: System.getenv("CENTRAL_PORTAL_PASSWORD")
                    ?: System.getenv("OSSRH_PASSWORD") ?: ""
            }
        }
        maven {
            name = "githubPackages"
            val targetRepo = (project.findProperty("githubPackagesRepo")?.toString()
                ?: System.getenv("GITHUB_REPOSITORY")
                ?: "Stirling-Tools/JPDFium")
            url = project.uri("https://maven.pkg.github.com/$targetRepo")
            credentials {
                username = project.findProperty("githubActor")?.toString()
                    ?: System.getenv("GITHUB_ACTOR") ?: ""
                password = project.findProperty("githubToken")?.toString()
                    ?: System.getenv("GITHUB_TOKEN") ?: ""
            }
        }
    }
}

/**
 * Configures in-memory PGP signing for [publication] when signing credentials
 * are available (Gradle properties first, then environment variables).
 */
fun SigningExtension.configureJpdfiumSigning(publication: Publication) {
    val signingKey = project.findProperty("signing.key")?.toString() ?: System.getenv("GPG_SIGNING_KEY")
    val signingPassword = project.findProperty("signing.password")?.toString() ?: System.getenv("GPG_SIGNING_PASSWORD")
    if (signingKey != null && signingPassword != null) {
        useInMemoryPgpKeys(signingKey, signingPassword)
        sign(publication)
    }
}

/**
 * Applies the shared JPDFium POM metadata payload: URL, optional MIT license,
 * developers, and SCM. Callers set the artifact-specific name and description
 * and may replace/extend the license list.
 */
fun MavenPom.configureJpdfiumPom(
    artifactName: String,
    artifactDescription: String,
    includeMitLicense: Boolean = true,
) {
    name.set(artifactName)
    description.set(artifactDescription)
    url.set("https://github.com/Stirling-Tools/JPDFium")

    if (includeMitLicense) {
        licenses {
            license {
                name.set("MIT License")
                url.set("https://opensource.org/licenses/MIT")
            }
        }
    }

    developers {
        developer {
            id.set("stirling-tools")
            name.set("Stirling Tools")
            url.set("https://github.com/Stirling-Tools")
        }
    }

    scm {
        connection.set("scm:git:git://github.com/Stirling-Tools/JPDFium.git")
        developerConnection.set("scm:git:ssh://github.com/Stirling-Tools/JPDFium.git")
        url.set("https://github.com/Stirling-Tools/JPDFium")
    }
}
