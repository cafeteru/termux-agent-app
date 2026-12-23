plugins {
    id("com.android.application")
    id("jacoco")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.termux.agent"
    compileSdk = 35

    buildTypes {
        getByName("debug") {
            enableUnitTestCoverage = true
        }
    }

    defaultConfig {
        applicationId = "com.termux.agent"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_25
        targetCompatibility = JavaVersion.VERSION_25
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                it.useJUnitPlatform()
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.navigation:navigation-compose:2.8.3")
    implementation("com.github.mwiede:jsch:0.2.21")

    debugImplementation("androidx.compose.ui:ui-test-manifest")
    val junitBom = platform("org.junit:junit-bom:5.14.4")
    testImplementation(junitBom)
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine")
    testImplementation(composeBom)
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("org.apache.sshd:sshd-core:2.14.0")
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxParallelForks = 1
    maxHeapSize = "1536m"
    jvmArgs("-XX:+UseParallelGC")
    testLogging {
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}

jacoco {
    toolVersion = "0.8.16"
}

val coverageClasses = fileTree(
    layout.buildDirectory.dir("intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")
) {
    exclude(
        "com/termux/agent/presentation/**",
        "com/termux/agent/infrastructure/android/**"
    )
}
val coverageData = files(
    layout.buildDirectory.file("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec"),
    layout.buildDirectory.file("jacoco/testDebugE2E.exec")
)

tasks.register<JacocoReport>("jacocoTestReport") {
    dependsOn("testDebugUnitTest", "testDebugE2E")
    reports {
        xml.required.set(true)
        html.required.set(true)
    }
    sourceDirectories.setFrom(files("src/main/java"))
    classDirectories.setFrom(coverageClasses)
    executionData.setFrom(coverageData)
}

tasks.register<JacocoCoverageVerification>("verifyCoverage") {
    dependsOn("jacocoTestReport")
    classDirectories.setFrom(coverageClasses)
    executionData.setFrom(coverageData)
    violationRules {
        rule {
            limit {
                counter = "LINE"
                value = "COVEREDRATIO"
                minimum = "0.80".toBigDecimal()
            }
        }
    }
}

afterEvaluate {
    val testDebugUnitTest = tasks.named<Test>("testDebugUnitTest")

    testDebugUnitTest.configure {
        exclude("**/*E2ETest.class")
        exclude("**/*IntegrationTest.class")
        exclude("**/*ForegroundServiceTest.class")
    }

    tasks.register<Test>("testDebugE2E") {
        description = "Runs Robolectric and Compose end-to-end tests."
        group = "verification"
        testClassesDirs = testDebugUnitTest.get().testClassesDirs
        classpath = testDebugUnitTest.get().classpath
        include("**/*E2ETest.class")
        include("**/*IntegrationTest.class")
        include("**/*ForegroundServiceTest.class")
    }

    tasks.register("testDebugAll") {
        description = "Runs unit tests and end-to-end tests."
        group = "verification"
        dependsOn(testDebugUnitTest, "testDebugE2E")
    }
}
