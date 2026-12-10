package io.github.jaqlig.wiflight

enum class MonitoringMode { OFF, FOREGROUND }

fun monitoringMode(enabled: Boolean, recovery: Boolean): MonitoringMode =
    if (enabled || recovery) MonitoringMode.FOREGROUND else MonitoringMode.OFF
