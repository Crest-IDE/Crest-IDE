package com.crestide.core.extensions.model

/**
 * Minimal SemVer 2.0 value used for registry compatibility and update checks.
 * Build metadata is validated but ignored for precedence (SemVer §10);
 * prerelease identifiers follow §11 precedence rules (numeric identifiers
 * compare numerically and sort before alphanumeric ones; a shorter
 * identifier list sorts before a longer one on a common prefix).
 */
data class SemanticVersion(
    val major: Long,
    val minor: Long,
    val patch: Long,
    val prerelease: List<String> = emptyList()
) : Comparable<SemanticVersion> {

    override fun compareTo(other: SemanticVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (prerelease.isEmpty() && other.prerelease.isEmpty()) return 0
        if (prerelease.isEmpty()) return 1 // release > prerelease
        if (other.prerelease.isEmpty()) return -1
        for (i in 0 until minOf(prerelease.size, other.prerelease.size)) {
            val a = prerelease[i]
            val b = other.prerelease[i]
            if (a == b) continue
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            return when {
                aNum != null && bNum != null -> aNum.compareTo(bNum)
                aNum != null -> -1 // numeric < alphanumeric
                bNum != null -> 1
                else -> a.compareTo(b)
            }
        }
        return prerelease.size.compareTo(other.prerelease.size)
    }

    companion object {
        private val REGEX = Regex(
            """^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)""" +
                """(?:-((?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\.(?:0|[1-9]\d*|\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?""" +
                """(?:\+([0-9a-zA-Z-]+(?:\.[0-9a-zA-Z-]+)*))?$"""
        )

        fun parse(text: String?): SemanticVersion? {
            val value = text?.trim()?.removePrefix("v") ?: return null
            val match = REGEX.matchEntire(value) ?: return null
            val (major, minor, patch, prerelease) = match.destructured
            return SemanticVersion(
                major = major.toLongOrNull() ?: return null,
                minor = minor.toLongOrNull() ?: return null,
                patch = patch.toLongOrNull() ?: return null,
                prerelease = if (prerelease.isEmpty()) emptyList() else prerelease.split(".")
            )
        }
    }
}
