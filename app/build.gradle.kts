plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nurungji.tripexpense"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nurungji.tripexpense"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0.0"
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    signingConfigs {
        getByName("debug") {
            val candidates = listOfNotNull(
                System.getenv("NURUNGJI_KEYSTORE"),
                System.getenv("HOME")?.let { "$it/.android/debug.keystore" },
                "/workspace/.android/debug.keystore"
            )
            val store = candidates.map { File(it) }.firstOrNull { it.exists() }
            if (store != null) {
                storeFile = store
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
                logger.lifecycle("디버그 서명 키: ${store.absolutePath}")
            } else {
                logger.warn("디버그 키스토어를 찾지 못했습니다 — 기본 서명을 사용합니다")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += setOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

tasks.withType<Test>().configureEach {
    // 이 환경은 스레드 수가 제한되어 있어 테스트 JVM 을 작게 띄운다
    maxParallelForks = 1
    jvmArgs("-Xmx768m", "-XX:ActiveProcessorCount=2")
    // 미리보기용 상태 JSON 을 프로젝트 폴더에 떨어뜨릴 수 있게 경로를 넘긴다
    systemProperty("tripexpense.projectDir", rootProject.projectDir.absolutePath)
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
