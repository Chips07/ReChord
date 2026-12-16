package com.music.bitchord.data.sources.module

/**
 * The JavaScript module engine [com.music.bitchord.data.sources.ModuleSource]
 * drives. On the JVM it is the QuickJS one the phone always had; iOS has no
 * QuickJS build, and answers every call with a failure until its
 * JavaScriptCore engine exists, so module sources read as unavailable there.
 */
expect class ModuleManager() {
    class LoadedModule

    suspend fun fetchIndex(sourceUrl: String): Result<List<SpineModule>>

    suspend fun loadModule(
        module: SpineModule,
        resolveBaseUrl: suspend (String) -> String = { it },
    ): Result<LoadedModule>

    suspend fun searchTracks(
        loaded: LoadedModule,
        query: String,
        limit: Int = 50,
        settings: Map<String, String> = emptyMap(),
    ): Result<ModuleSearchResponse>

    suspend fun getStreamUrl(
        loaded: LoadedModule,
        trackId: String,
        quality: String = "",
        settings: Map<String, String> = emptyMap(),
    ): Result<ModuleStreamResponse>
}
