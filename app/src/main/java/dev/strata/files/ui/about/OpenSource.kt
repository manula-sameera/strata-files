package dev.strata.files.ui.about

import androidx.annotation.RawRes
import dev.strata.files.R

/**
 * Open-source code shipped in the app. [groups] are the Maven groups it comes from (a group also covers the ones
 * below it), [texts] the licence and the notices to show with it.
 */
class OpenSource(val name: String, val by: String, val licence: String, val url: String, val groups: List<String>, @param:RawRes val texts: List<Int>)

private const val APACHE = "Apache License 2.0"

private fun apache(name: String, by: String, url: String, vararg groups: String, notice: Int? = null) =
    OpenSource(name, by, APACHE, url, groups.toList(), listOfNotNull(notice, R.raw.licence_apache_2))

/** Everything in the release runtime classpath; OpenSourceTest checks that no direct dependency is missing. */
val openSourceLibraries: List<OpenSource> = listOf(
    apache("Accompanist", "The Android Open Source Project", "https://github.com/google/accompanist", "com.google.accompanist"),
    apache("Android Jetpack", "The Android Open Source Project", "https://developer.android.com/jetpack/androidx", "androidx"),
    apache("AndroidSVG", "Paul LeBeau, Cave Rock Software", "https://github.com/BigBadaboom/androidsvg", "com.caverock"),
    apache("Apache Commons", "The Apache Software Foundation", "https://commons.apache.org", "org.apache.commons", "commons-codec", "commons-io", "commons-net", notice = R.raw.notice_commons),
    apache("Apache FtpServer and MINA", "The Apache Software Foundation", "https://mina.apache.org", "org.apache.ftpserver", "org.apache.mina", notice = R.raw.notice_ftpserver),
    apache("AppAuth for Android", "The AppAuth authors", "https://github.com/openid/AppAuth-Android", "net.openid"),
    OpenSource("Bouncy Castle", "The Legion of the Bouncy Castle Inc.", "MIT License", "https://www.bouncycastle.org", listOf("org.bouncycastle"), listOf(R.raw.licence_bouncycastle)),
    OpenSource("Checker Framework qualifiers", "The Checker Framework developers", "MIT License", "https://checkerframework.org", listOf("org.checkerframework"), listOf(R.raw.licence_checker)),
    apache("Coil", "Coil contributors", "https://github.com/coil-kt/coil", "io.coil-kt.coil3"),
    apache("Compose Multiplatform", "JetBrains", "https://github.com/JetBrains/compose-multiplatform", "org.jetbrains.compose", "org.jetbrains.androidx"),
    apache("Guava and Java annotations", "Google", "https://github.com/google/guava", "com.google.guava", "com.google.code.findbugs", "com.google.errorprone", "com.google.j2objc", "org.jspecify"),
    apache("Kotlin and kotlinx", "JetBrains and Kotlin contributors", "https://kotlinlang.org", "org.jetbrains.kotlin", "org.jetbrains.kotlinx", "org.jetbrains"),
    apache("libsu", "John Wu", "https://github.com/topjohnwu/libsu", "com.github.topjohnwu.libsu"),
    OpenSource("junrar", "junrar contributors; UnRAR by Alexander Roshal", "UnRAR licence", "https://github.com/junrar/junrar", listOf("com.github.junrar"), listOf(R.raw.licence_unrar)),
    OpenSource("MBassador", "Benjamin Diedrichsen", "MIT License", "https://github.com/bennidi/mbassador", listOf("net.engio"), listOf(R.raw.licence_mbassador)),
    apache("OkHttp and Okio", "Square", "https://square.github.io/okhttp/", "com.squareup.okhttp3", "com.squareup.okio", notice = R.raw.notice_public_suffix),
    apache("Poko", "Drew Hamilton", "https://github.com/drewhamilton/Poko", "dev.drewhamilton.poko"),
    OpenSource("Protocol Buffers", "Google", "BSD 3-Clause License", "https://protobuf.dev", emptyList(), listOf(R.raw.licence_protobuf)),
    OpenSource("SLF4J", "QOS.ch", "MIT License", "https://www.slf4j.org", listOf("org.slf4j"), listOf(R.raw.licence_slf4j)),
    OpenSource("smbj-rpc", "Rapid7", "BSD 3-Clause License", "https://github.com/rapid7/smbj-rpc", listOf("com.rapid7.client"), listOf(R.raw.licence_dcerpc)),
    apache("sshj, smbj and asn-one", "Jeroen van Erp and contributors", "https://github.com/hierynomus", "com.hierynomus", notice = R.raw.notice_sshj),
    apache("Telephoto", "Saket Narayan", "https://github.com/saket/telephoto", "me.saket.telephoto"),
    OpenSource("XZ for Java", "The XZ for Java authors and contributors", "BSD Zero Clause License", "https://tukaani.org/xz/java.html", listOf("org.tukaani"), listOf(R.raw.licence_xz)),
    apache("Zip4j", "Srikanth Reddy Lingala", "https://github.com/srikanth-lingala/zip4j", "net.lingala.zip4j"),
    apache("ZXing", "ZXing authors", "https://github.com/zxing/zxing", "com.google.zxing"),
)
