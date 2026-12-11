package com.nuvio.app.features.sports

import platform.Foundation.NSTimeZone
import platform.Foundation.localTimeZone

internal actual fun bujuuDeviceTimeZoneId(): String = NSTimeZone.localTimeZone.name
