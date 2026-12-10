plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Java 17 bytecode to match the Android module; builds on any JDK 17+.
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    api(project(":net:common"))
    implementation(libs.sshj)
    implementation(libs.bouncycastle.prov)
    implementation(libs.bouncycastle.pkix)
    testImplementation(libs.sshd.core)
    testImplementation(libs.sshd.sftp)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.slf4j.nop)
}

// Non-ASCII file names in tests need a UTF-8 locale for the JVM's file system encoding.
tasks.test {
    environment("LC_ALL", "C.UTF-8")
}
