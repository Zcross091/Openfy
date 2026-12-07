package com.openfy.music.util

import io.ktor.util.date.getTimeMillis
import kotlin.random.Random
import kotlinx.coroutines.delay

object PlatformTime {
    fun currentTimeMillis(): Long = getTimeMillis()
    fun currentTimeSeconds(): Long = getTimeMillis() / 1000L

    fun randomDouble(): Double = Random.nextDouble()

    suspend fun sleep(millis: Long) = delay(millis)
}
