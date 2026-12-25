import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun resolveConfig(name: String): String? {
    val gradleProp = providers.gradleProperty(name).orNull?.trim()
    if (!gradleProp.isNullOrEmpty()) return gradleProp

    val envVar = System.getenv(name)?.trim()
    if (!envVar.isNullOrEmpty()) return envVar

    val localProp = localProperties.getProperty(name)?.trim()
    if (!localProp.isNullOrEmpty()) return localProp

    return null
}

val keystorePath = resolveConfig("ANDROID_KEYSTORE_PATH")
val keystorePassword = resolveConfig("ANDROID_KEYSTORE_PASSWORD")
val keyAliasValue = resolveConfig("ANDROID_KEY_ALIAS")
val keyPasswordValue = resolveConfig("ANDROID_KEY_PASSWORD")
val hasReleaseSigning = !keystorePath.isNullOrBlank() &&
    file(keystorePath).exists() &&
    !keystorePassword.isNullOrBlank() &&
    !keyAliasValue.isNullOrBlank() &&
    !keyPasswordValue.isNullOrBlank()

android {
    namespace = "com.fridge.manager"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.mjcode.fridgemanager"
        minSdk = 26
        targetSdk = 36
        versionCode = resolveConfig("ANDROID_VERSION_CODE")?.toIntOrNull() ?: 1
        versionName = resolveConfig("ANDROID_VERSION_NAME") ?: "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val apiBaseUrl = resolveConfig("API_BASE_URL") ?: "https://myfridges.duckdns.org/api/v1/"
        buildConfigField("String", "API_BASE_URL", "\"$apiBaseUrl\"")

        val enableInAppApkUpdater = resolveConfig("ENABLE_IN_APP_APK_UPDATER")
            ?.equals("true", ignoreCase = true) == true
        buildConfigField("boolean", "ENABLE_IN_APP_APK_UPDATER", enableInAppApkUpdater.toString())
    }

    signingConfigs {
        create("release") {
            if (hasReleaseSigning) {
                storeFile = file(keystorePath!!)
                storePassword = keystorePassword
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
            }
        }
    }

    buildTypes {
        release {
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            ndk {
                debugSymbolLevel = "SYMBOL_TABLE"
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            // Robolectric 이 매니페스트·리소스를 읽을 수 있게 한다 (Phase 43)
            isIncludeAndroidResources = true
        }
    }
    // Phase 239: PR 검사에서 lint 를 돌린다. 지금까지 쌓인 항목은 lint-baseline.xml 에 적어 두어 통과시키고,
    // 새로 생긴 오류(Error)만 빌드를 실패시킨다. 기준 파일을 다시 만들 때는 lint-baseline.xml 을 지우고
    // `gradle -p android :app:lintDebug` 를 한 번 돌린다(만든 뒤 한 번은 실패로 끝나는 것이 정상).
    lint {
        baseline = file("lint-baseline.xml")
        abortOnError = true
        // 릴리스 빌드(assembleRelease) 중에 lint 를 또 돌리지 않는다. 배포 시간·결과를 바꾸지 않기 위해서다.
        checkReleaseBuilds = false
        checkDependencies = false
        // 새 버전이 나올 때마다(그리고 실행 환경의 캐시에 따라) 내용이 바뀌는 항목이라 기준 파일과 어긋난다.
        disable += setOf("GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable")
        textReport = true
        xmlReport = true
        htmlReport = true
    }
    sourceSets {
        // Phase 55: 내보낸 Room 스키마 JSON 을 assets 로 넣어 MigrationTestHelper 가 읽게 한다.
        // Robolectric 단위 테스트는 test 소스 세트 assets 가 아니라 앱의 mergeDebugAssets 를 읽으므로 debug 에 넣는다
        // (debug APK 에만 JSON 몇 KB 가 들어가고 release 에는 들어가지 않는다). 기기 테스트는 androidTest.
        getByName("debug").assets.srcDir("$projectDir/schemas")
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

// Phase 55: Room 스키마를 버전별 JSON 으로 내보내 저장소에 보관한다 (다음 버전 Migration 작성·검증 기준)
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Phase 43: Robolectric 이 테스트 실행 중에 Maven Central 에서 프레임워크 jar 를 직접 내려받으면
// 요청 제한(429) 때 테스트가 통째로 실패한다. Gradle 이 의존성으로 받아(재시도·캐시) 오프라인 모드로 넘긴다.
// 같은 모듈의 두 버전(SDK 34·35)이 모두 필요하므로, 버전 충돌 해소로 하나만 남지 않게 버전마다 따로 해석한다.
val robolectricAndroidAllJars = listOf(libs.robolectric.android.all.sdk34, libs.robolectric.android.all.sdk35).map { jar ->
    configurations.detachedConfiguration(dependencies.create(jar.get())).apply { isTransitive = false }
}
val robolectricAndroidAllDir = layout.buildDirectory.dir("robolectric-android-all")
val copyRobolectricAndroidAll by tasks.registering(Sync::class) {
    from(robolectricAndroidAllJars)
    into(robolectricAndroidAllDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(copyRobolectricAndroidAll)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", robolectricAndroidAllDir.get().asFile.absolutePath)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.hilt.work)
    ksp(libs.hilt.ext.compiler)
    implementation(libs.hilt.navigation.compose)

    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    implementation(libs.work.runtime.ktx)
    implementation(libs.datastore.preferences)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.okhttp.mockwebserver)
    // Phase 43: Room 캐시 폴백 검증 (JVM에서 실제 Room + MockWebServer)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    // Phase 52: 알림 예약 정책(시각 변경 시만 재예약) 검증
    testImplementation(libs.work.testing)
    // Phase 55: Room 스키마(v6) 생성·열기 검증 (MigrationTestHelper)
    testImplementation(libs.room.testing)
    // Phase 160: Robolectric 위에서 Compose 화면을 그려 보는 화면 테스트(createComposeRule).
    // ComponentActivity 를 등록하는 ui-test-manifest 는 아래 debugImplementation 으로 이미 들어간다.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.work.testing)
    androidTestImplementation(libs.room.testing)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
