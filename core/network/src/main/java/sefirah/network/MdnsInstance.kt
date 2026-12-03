package sefirah.network

/** Maps a DNS-SD service instance to the Sefirah device ID it advertises. */
object MdnsInstance {
    const val DEVICE_ID_PROPERTY = "deviceId"
    private val conflictSuffix = Regex("""\s\(\d+\)$""")

    /**
     * mDNS responders rename an instance to "name (2)" after a probe conflict (RFC 6762 §9),
     * so the instance name is only a hint. Prefer the advertised TXT device ID, otherwise
     * strip the conflict suffix.
     */
    fun toDeviceId(instance: String, attributes: Map<String, ByteArray?>? = null): String {
        val advertised = attributes?.get(DEVICE_ID_PROPERTY)?.toString(Charsets.UTF_8)?.trim()
        if (!advertised.isNullOrEmpty()) return advertised
        return instance.trim().replace(conflictSuffix, "")
    }
}
