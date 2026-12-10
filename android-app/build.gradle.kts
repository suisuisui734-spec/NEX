plugins {
    id("com.android.application")
}

android {
    namespace = "com.suisuisui.nex"
    compileSdk = 35
    ndkVersion = "26.3.11579264"

    defaultConfig {
        applicationId = "com.suisuisui.nex"
        minSdk = 26
        targetSdk = 28
        versionCode = 15
        versionName = "0.16.3"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        externalNativeBuild {
            cmake {
                arguments += listOf("-DNEX_BUILD_TESTS=OFF")
                cppFlags += listOf("-std=c++20")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../CMakeLists.txt")
            version = "3.22.1"
        }
    }

    dependencies {
        implementation("androidx.annotation:annotation:1.8.2")
        implementation("androidx.core:core:1.13.1")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}
