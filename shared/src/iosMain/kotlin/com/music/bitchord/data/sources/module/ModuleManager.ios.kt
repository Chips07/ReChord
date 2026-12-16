package com.music.bitchord.data.sources.module

/** No QuickJS on iOS yet: module sources answer nothing until a JavaScriptCore engine lands. */
actual class ModuleManager actual constructor() {
    actual class LoadedModule

    private fun <T> unavailable(): Result<T> =
        Result.failure(UnsupportedOperationException("JavaScript modules aren't available on iOS yet"))

    actual suspend fun fetchIndex(sourceUrl: String): Result<List<SpineModule>> = unavailable()

    actual suspend fun loadModule(
        module: SpineModule,
        resolveBaseUrl: suspend (String) -> String,
    ): Result<LoadedModule> = unavailable()

    actual suspend fun searchTracks(
        loaded: LoadedModule,
        query: String,
        limit: Int,
        settings: Map<String, String>,
    ): Result<ModuleSearchResponse> = unavailable()

    actual suspend fun getStreamUrl(
        loaded: LoadedModule,
        trackId: String,
        quality: String,
        settings: Map<String, String>,
    ): Result<ModuleStreamResponse> = unavailable()
}
