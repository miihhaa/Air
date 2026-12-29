package com.air.proxy.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class AirStore(context: Context) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val file = File(context.applicationContext.filesDir, "air_state.json")

    private val _state = MutableStateFlow(load())
    val state: StateFlow<AirState> = _state.asStateFlow()

    fun reload() {
        _state.value = load()
    }

    fun update(transform: (AirState) -> AirState) {
        val next = transform(_state.value)
        _state.value = next
        save(next)
    }

    private fun load(): AirState {
        if (!file.exists()) return AirState()
        return runCatching {
            json.decodeFromString<AirState>(file.readText())
        }.getOrElse { AirState() }
    }

    private fun save(state: AirState) {
        runCatching {
            val tmp = File(file.parentFile, "air_state.json.tmp")
            tmp.writeText(json.encodeToString(state))
            tmp.renameTo(file)
        }
    }
}
