pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // libsu (root shell) is only published on JitPack; nothing else may resolve from there.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.topjohnwu.libsu") }
        }
    }
}

rootProject.name = "StrataFiles"

include(":app")
include(":core:vfs")
include(":core:archive")
include(":net:common")
include(":net:ftp")
include(":net:sftp")
include(":net:smb")
include(":net:webdav")
include(":net:s3")
include(":server:ftp")
include(":server:http")
include(":core:analyzer")
include(":core:root")
include(":core:backup")
include(":core:crypto")
include(":core:gesture")
include(":net:download")
include(":net:upnp")
include(":net:transfer")
include(":net:cloud")
include(":net:update")
include(":core:syntax")
include(":core:templates")
include(":core:office")
include(":core:rename")
include(":core:compare")
include(":core:vault")
