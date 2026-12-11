package com.nuvio.app.features.sports

internal actual fun bujuuDeviceTimeZoneId(): String = java.util.TimeZone.getDefault().id ?: ""
