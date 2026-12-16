package com.music.bitchord.ui.components

/**
 * The [maxSize] most recently used entries. A read moves an entry to the young
 * end; a write past [maxSize] drops the oldest. Not thread-safe, like the map it
 * replaces; callers that need it lock. On the JVM it is the access-ordered
 * `LinkedHashMap` it always was, so a hit allocates nothing.
 */
expect class LruMap<K, V>(maxSize: Int) : MutableMap<K, V>
