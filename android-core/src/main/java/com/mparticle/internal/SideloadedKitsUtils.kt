package com.mparticle.internal

import androidx.annotation.RestrictTo
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.BigInteger

object SideloadedKitsUtils {
    private const val MIN_SIDELOADED_KIT_ID = 1000000
    private val MIN_INT_BD = BigDecimal.valueOf(Int.MIN_VALUE.toLong())
    private val MAX_INT_BD = BigDecimal.valueOf(Int.MAX_VALUE.toLong())

    fun combineConfig(kitConfig: JSONArray?, kits: List<SideloadedKit>): JSONArray = combineConfig(kitConfig, kits, null, null)

    @RestrictTo(RestrictTo.Scope.LIBRARY_GROUP)
    fun combineConfig(
        kitConfig: JSONArray?,
        kits: List<SideloadedKit>,
        trustedSideloadedConfig: JSONArray?,
        outTrustedSideloadedConfig: JSONArray?,
    ): JSONArray {
        val results = JSONArray()
        val addedIds = mutableSetOf<Int>()
        kitConfig?.let { remoteKitConfig ->
            for (i in 0 until remoteKitConfig.length()) {
                val kit = remoteKitConfig.getJSONObject(i)
                val id = extractExactIntId(kit) ?: continue
                if (id < MIN_SIDELOADED_KIT_ID && addedIds.add(id)) {
                    results.put(kit)
                }
            }
        }
        val trustedSideloadedById = LinkedHashMap<Int, JSONObject>()
        trustedSideloadedConfig?.let { trusted ->
            for (i in 0 until trusted.length()) {
                val entry = trusted.optJSONObject(i) ?: continue
                val id = extractExactIntId(entry) ?: continue
                if (id >= MIN_SIDELOADED_KIT_ID && !trustedSideloadedById.containsKey(id)) {
                    trustedSideloadedById[id] = entry
                }
            }
        }
        var kitIdLookupFailed = false
        val seenSideloadedIds = mutableSetOf<Int>()
        for (i in kits.indices) {
            val kit = kits[i]
            val kitId = try {
                kit.kitId()
            } catch (e: Exception) {
                Logger.error("Failed to read configuration for a sideloaded kit.")
                kitIdLookupFailed = true
                continue
            }
            if (kitId < MIN_SIDELOADED_KIT_ID) {
                Logger.warning(
                    "Skipping sideloaded kit ${safeKitName(kit)} with id $kitId: sideloaded kit IDs must be >= $MIN_SIDELOADED_KIT_ID.",
                )
                continue
            }
            seenSideloadedIds.add(kitId)
            if (!addedIds.add(kitId)) {
                continue
            }
            var exportFailed = false
            val config = try {
                kit.getJsonConfig()
            } catch (e: Exception) {
                Logger.error("Failed to read configuration for a sideloaded kit.")
                exportFailed = true
                null
            }
            if (config != null && extractExactIntId(config) == kitId) {
                results.put(config)
                outTrustedSideloadedConfig?.put(config)
            } else if (exportFailed || config != null) {
                trustedSideloadedById[kitId]?.let {
                    results.put(it)
                    outTrustedSideloadedConfig?.put(it)
                }
            }
        }
        if (kitIdLookupFailed) {
            for ((trustedId, trustedEntry) in trustedSideloadedById) {
                if (trustedId !in seenSideloadedIds && addedIds.add(trustedId)) {
                    results.put(trustedEntry)
                    outTrustedSideloadedConfig?.put(trustedEntry)
                }
            }
        }
        return results
    }

    private fun safeKitName(kit: SideloadedKit): String {
        val name: String? =
            try {
                kit.getName()
            } catch (e: Exception) {
                null
            }
        if (!name.isNullOrBlank()) {
            return name
        }
        return kit.javaClass.simpleName.ifBlank { "unknown" }
    }

    private fun extractExactIntId(obj: JSONObject): Int? {
        val raw = obj.opt("id") ?: return null
        return when (raw) {
            is Int -> raw
            is Byte -> raw.toInt()
            is Short -> raw.toInt()
            is Long -> if (raw in Int.MIN_VALUE..Int.MAX_VALUE) raw.toInt() else null
            is BigInteger -> parseExactInt(BigDecimal(raw))
            is BigDecimal -> parseExactInt(raw)
            is Number -> {
                val doubleVal = raw.toDouble()
                if (doubleVal.isNaN() || doubleVal.isInfinite()) {
                    null
                } else {
                    parseExactInt(BigDecimal.valueOf(doubleVal))
                }
            }
            is String -> {
                val trimmed = raw.trim { it <= ' ' }
                if (trimmed.isEmpty() || !isAsciiNumericString(trimmed)) {
                    null
                } else {
                    trimmed.toIntOrNull()
                        ?: try {
                            parseExactInt(BigDecimal(trimmed))
                        } catch (e: NumberFormatException) {
                            null
                        }
                }
            }
            else -> null
        }
    }

    private fun isAsciiNumericString(value: String): Boolean {
        for (i in value.indices) {
            val ch = value[i]
            val valid =
                (ch in '0'..'9') ||
                    ch == '+' ||
                    ch == '-' ||
                    ch == '.' ||
                    ch == 'e' ||
                    ch == 'E'
            if (!valid) {
                return false
            }
        }
        return true
    }

    private fun parseExactInt(value: BigDecimal): Int? {
        if (value.signum() == 0) {
            return 0
        }
        if (value.compareTo(MIN_INT_BD) < 0 || value.compareTo(MAX_INT_BD) > 0) {
            return null
        }
        return try {
            if (value.stripTrailingZeros().scale() > 0) {
                null
            } else {
                value.intValueExact()
            }
        } catch (e: ArithmeticException) {
            null
        }
    }
}
