package com.vsense.app

import java.util.Locale

object MapsLinks {
    fun destination(lat: Double, lng: Double): String {
        require(lat.isFinite() && lng.isFinite() && lat in -90.0..90.0 && lng in -180.0..180.0) { "Invalid location coordinates" }
        return String.format(Locale.US, "https://www.google.com/maps/dir/?api=1&destination=%.7f,%.7f", lat, lng)
    }
}
