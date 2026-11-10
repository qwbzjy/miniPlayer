pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // 本机预置的 libvlc-all 92MB 大包,避免每次从远端下载
        mavenLocal()
        google()
        mavenCentral()
    }
}

rootProject.name = "miniPlayer"
include(":app")
