package com.example.backgroundkiller

fun isRootAvailable(): Boolean {
    return try {
        Runtime.getRuntime().exec("su -c id").waitFor() == 0
    } catch (e: Exception) { false }
}