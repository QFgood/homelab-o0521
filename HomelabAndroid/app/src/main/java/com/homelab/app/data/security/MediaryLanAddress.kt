package com.homelab.app.data.security

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun isMediaryLanAddress(raw: String): Boolean {
    val input = raw.trim()
    val url = (if ("://" in input) input else "http://$input").toHttpUrlOrNull() ?: return false
    if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.encodedPath != "/" ||
        url.query != null || url.fragment != null
    ) return false
    val octets = url.host.split('.').map { it.toIntOrNull() ?: return false }
    if (octets.size != 4 || octets.any { it !in 0..255 }) return false
    val (first, second) = octets
    return first == 10 || (first == 172 && second in 16..31) || (first == 192 && second == 168)
}
