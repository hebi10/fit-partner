package com.haebi.fitpartner.navigation

enum class AppTab(val key: String, val screenId: String) {
    STATUS("status", "S07"),
    COMMUNITY("community", "S26"),
    WORKOUT("workout", "S10"),
    SERVICE("service", "S28"),
    SETTINGS("settings", "S38");

    companion object {
        val default = WORKOUT
        fun fromKey(value: String?): AppTab = entries.firstOrNull { it.key == value } ?: default
    }
}
