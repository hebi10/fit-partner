pluginManagement {
    // Resolve the official KSP implementation at the exact version in the plugin request.
    // Avoid the separate marker POM lookup that repeatedly failed on cold CI runners.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "com.google.devtools.ksp") {
                val version = requireNotNull(requested.version) { "Pinned KSP version required" }
                require(version.matches(Regex("[0-9]+[.][0-9]+[.][0-9]+")))
                useModule("com.google.devtools.ksp:symbol-processing-gradle-plugin:$version")
            }
        }
    }
    repositories {
        google { content { excludeGroup("com.google.devtools.ksp") } }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google { content { excludeGroup("com.google.devtools.ksp") } }
        mavenCentral()
    }
}
rootProject.name = "FitPartner"
include(":app")
