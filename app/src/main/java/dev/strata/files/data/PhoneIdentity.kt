package dev.strata.files.data

import android.content.Context
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.util.UUID

/**
 * How phones running Strata Files tell each other apart on the local network. Device names repeat (two phones
 * of the same model), so each install has a random id, sent in the NSD TXT record next to the name. The id
 * says nothing about the phone or its owner and is made again after a reinstall.
 */
class PhoneIdentity(context: Context) {
    private val prefs = context.getSharedPreferences("phone_identity", Context.MODE_PRIVATE)

    /** This install's id, made on first use. */
    val id: String by lazy {
        prefs.getString(KEY_ID, null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(KEY_ID, it).apply() }
    }

    /** The saved FTP location made by pairing with the phone whose id is [phoneId], if any. */
    fun pairedLocation(phoneId: String): String? = prefs.getString(KEY_PAIRED + phoneId, null)

    fun setPairedLocation(phoneId: String, locationId: String) = prefs.edit().putString(KEY_PAIRED + phoneId, locationId).apply()

    companion object {
        /** TXT record attribute holding the install id. */
        const val ATTRIBUTE = "id"
        private const val KEY_ID = "id"
        private const val KEY_PAIRED = "paired."

        /** The install id a resolved service announced, or null (an older build). */
        fun idOf(info: NsdServiceInfo): String? = info.attributes[ATTRIBUTE]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }

        /** The address to connect to: an IPv4 one when the service has several (IPv6 link-local often fails). */
        fun hostOf(info: NsdServiceInfo): InetAddress? {
            val all: List<InetAddress> = if (Build.VERSION.SDK_INT >= 34) info.hostAddresses else emptyList()
            @Suppress("DEPRECATION")
            return all.firstOrNull { it is Inet4Address } ?: all.firstOrNull() ?: info.host
        }
    }
}
