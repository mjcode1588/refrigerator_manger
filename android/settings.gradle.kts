pluginManagement {
    repositories {
        google()
        // Maven Central 의 Google 공식 미러를 먼저 쓴다. CI 러너에서 repo.maven.apache.org 가
        // 요청 제한(429)으로 큰 파일 다운로드를 거절하는 경우가 있다 (2026-12-14 PR 검사). 미러에 없으면 mavenCentral() 로 넘어간다.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            name = "MavenCentralGoogleMirror"
            mavenContent { releasesOnly() }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Maven Central 의 Google 공식 미러를 먼저 쓴다. CI 러너에서 repo.maven.apache.org 가
        // 요청 제한(429)으로 큰 파일 다운로드를 거절하는 경우가 있다 (2026-12-14 PR 검사). 미러에 없으면 mavenCentral() 로 넘어간다.
        maven("https://maven-central.storage-download.googleapis.com/maven2/") {
            name = "MavenCentralGoogleMirror"
            mavenContent { releasesOnly() }
        }
        mavenCentral()
    }
}

rootProject.name = "RefrigeratorManager"
include(":app")
