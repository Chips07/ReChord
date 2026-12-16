package com.music.bitchord.data.sources

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * A bounded map by key, least recently used out first, every call under one
 * lock: what `Collections.synchronizedMap` over an access-ordered
 * `LinkedHashMap` with `removeEldestEntry` was, in common code.
 */
class LruRows<V>(private val max: Int) {
    private val map = LinkedHashMap<String, V>()
    private val lock = SynchronizedObject()

    operator fun get(key: String): V? = synchronized(lock) {
        map.remove(key)?.also { map[key] = it }
    }

    operator fun set(key: String, value: V): Unit = synchronized(lock) {
        map.remove(key)
        map[key] = value
        while (map.size > max) map.remove(map.keys.first())
    }

    fun clear(): Unit = synchronized(lock) { map.clear() }
}
