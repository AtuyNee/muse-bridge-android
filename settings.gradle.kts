// Muse Bridge — open source (MIT).
// On the maintainer's build VM, Maven Central / Google Maven are unreachable
// from the Gradle daemon, so a local artifact mirror is used when present
// (set LOCAL_MAVEN_REPO, or place it at ~/workspace/tools/local-maven).
// Public clones fall back to the normal public repositories.
import java.io.File

fun localMirrorDir(): File? {
    val candidates = listOfNotNull(
        System.getenv("LOCAL_MAVEN_REPO"),
        System.getenv("HOME")?.let { "$it/workspace/tools/local-maven" }
    )
    return candidates.map(::File).firstOrNull { it.isDirectory }
}

pluginManagement {
    // pluginManagement is evaluated before the rest of this script, so the
    // mirror lookup is repeated here instead of reusing a top-level value.
    val pluginMirror = listOfNotNull(
        System.getenv("LOCAL_MAVEN_REPO"),
        System.getenv("HOME")?.let { "$it/workspace/tools/local-maven" }
    ).map { java.io.File(it) }.firstOrNull { it.isDirectory }
    repositories {
        if (pluginMirror != null) {
            maven { url = pluginMirror.toURI() }
        }
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        localMirrorDir()?.let { mirror ->
            maven { url = mirror.toURI() }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "muse-bridge-android"
include(":app")
