plugins {
    application
}

dependencies {
    implementation(libs.dexlib2)
}

sourceSets.main {
    java.srcDir("../app/src/main/java")
    java.include("**/DexIndex.java", "**/*Matcher.java", "**/InspectHost.java")
}

val verification by sourceSets.creating {
    compileClasspath += sourceSets.main.get().runtimeClasspath
    runtimeClasspath += compileClasspath
}

application {
    mainClass = "com.jasongzy.mirecorderenhancer.InspectHost"
}

tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.register<JavaExec>("verifySelection") {
    group = "verification"
    description = "Check the selected-records matcher against the three local Recorder APK fixtures"
    classpath = verification.runtimeClasspath
    mainClass = "com.jasongzy.mirecorderenhancer.VerifySelection"
    workingDir = rootProject.projectDir
}
