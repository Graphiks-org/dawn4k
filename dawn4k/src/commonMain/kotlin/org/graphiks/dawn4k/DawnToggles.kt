package org.graphiks.dawn4k

/**
 * Dawn toggles per native descriptor level. Toggle names are the build's toggle strings
 * (for example `allow_unsafe_apis`, `skip_validation`, `disable_robustness`); an unknown
 * name is a native warning, not a creation failure.
 */
data class DawnToggles(
    val instance: List<String> = emptyList(),
    val adapter: List<String> = emptyList(),
    val device: List<String> = emptyList(),
)
