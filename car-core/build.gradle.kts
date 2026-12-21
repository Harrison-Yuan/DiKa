plugins {
    id("org.jetbrains.kotlin.jvm")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // 车型配置块（assets/profiles/*.json）的解析。app 侧已用同一坐标，保持一致。
    implementation("org.json:json:20231013")
    testImplementation("junit:junit:4.13.2")
}
