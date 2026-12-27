import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvm()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.ktor.client.core)
            implementation(libs.serialization.json)
            implementation(libs.coroutines.core)
            implementation(libs.datetime)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
            implementation(libs.coroutines.test)
        }
        jvmMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.ktor.client.java)
            implementation(libs.coroutines.swing)
            implementation(libs.jna)
            implementation(libs.jna.platform)
        }
    }
}

compose.desktop {
    application {
        mainClass = "whybuy.MainKt"
        // 실행 중인 앱에 다른 프로세스가 자바 디버거를 붙여 키를 꺼내지 못하게 한다.
        jvmArgs("-XX:+DisableAttachMechanism")
        nativeDistributions {
            // 만드는 컴퓨터의 운영체제와 칩에 맞는 것만 나온다.
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi)
            // 파일 이름은 영어로 둔다. 실행 파일 이름이 한글이면 codesign이 실패한다.
            packageName = "WhyBuy"
            packageVersion = "1.2.0"
            // jdk.crypto.ec가 빠지면 묶은 앱에서만 HTTPS 연결이 실패할 수 있다.
            modules("java.net.http", "jdk.crypto.ec")
            macOS {
                bundleID = "app.whybuy.desktop"
                dockName = "왜샀지"
                infoPlist {
                    extraKeysRawXml = "<key>CFBundleDisplayName</key><string>왜샀지</string>"
                }
                // 배포할 때 scripts/release-mac.sh가 이 속성으로 인증서를 넘긴다.
                // 서명이 있어야 업데이트한 앱도 같은 앱으로 인정되어 키체인을 묻지 않고 읽는다.
                providers.gradleProperty("whybuy.signIdentity").orNull?.let {
                    signing {
                        sign.set(true)
                        identity.set(it)
                    }
                }
            }
            windows {
                // 관리자 권한 없이 설치한다.
                perUserInstall = true
                menu = true
                shortcut = true
                // 새 버전을 설치할 때 예전 버전을 바꿔치기하는 기준이다. 바꾸면 두 버전이 함께 남는다.
                upgradeUuid = "f66d205d-6efd-429a-a4fb-bbd3c0057706"
            }
        }
    }
}
