# Project-specific R8 rules. Network backends added in later milestones may need keep rules here.

# Network backends (release builds only; debug is not minified).
# Bouncy Castle registers algorithms by class name.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
# sshj and smbj load ciphers, key exchanges and message handlers reflectively.
-keep class net.schmizz.sshj.** { *; }
-keep class com.hierynomus.** { *; }
-keep class net.engio.mbassy.** { *; }
-keep class com.rapid7.client.dcerpc.** { *; }
-dontwarn javax.naming.**
-dontwarn org.ietf.jgss.**
-dontwarn javax.security.auth.**
-dontwarn org.slf4j.**
# Apache FtpServer / MINA
-keep class org.apache.ftpserver.** { *; }
-keep class org.apache.mina.** { *; }
-dontwarn org.springframework.**
-dontwarn org.apache.mina.**
-dontwarn org.apache.ftpserver.**
# Not on Android and not reached in normal use: java.rmi exceptions are thrown by dcerpc only for malformed
# RPC data; javax.el backs an mbassador filter feature smbj doesn't use.
-dontwarn java.rmi.**
-dontwarn javax.el.**
