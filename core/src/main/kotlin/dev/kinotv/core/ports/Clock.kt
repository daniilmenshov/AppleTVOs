package dev.kinotv.core.ports

fun interface Clock {
    fun elapsedMs(): Long
}
