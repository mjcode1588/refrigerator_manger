// 앱의 실제 네트워크 계층(ApiService.kt + Dtos.kt)을 Android SDK 없이 JVM에서 컴파일해
// 실행 중인 fridge-server에 붙여 보는 클라이언트 계약 E2E. 앱과 같은 Retrofit·Json 설정을 쓴다.
// 버전은 android/gradle/libs.versions.toml 과 맞춘다.
plugins {
    kotlin("jvm") version "2.0.21"
    kotlin("plugin.serialization") version "2.0.21"
    application
}

repositories { mavenCentral() }

val appNetwork = "../../android/app/src/main/java/com/fridge/manager/core/network"

sourceSets {
    main {
        kotlin.srcDir(appNetwork)
        kotlin.include("**/Dtos.kt", "**/ApiService.kt", "**/ContractE2e.kt")
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

kotlin { jvmToolchain(21) }

application {
    mainClass.set("ContractE2eKt")
    applicationDefaultJvmArgs = listOf("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}
