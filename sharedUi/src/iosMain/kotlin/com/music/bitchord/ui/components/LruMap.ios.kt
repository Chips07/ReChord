package com.music.bitchord.ui.components

/** Kotlin/Native's LinkedHashMap has no access order: a read is a remove and a put. */
actual class LruMap<K, V> actual constructor(private val maxSize: Int) : AbstractMutableMap<K, V>() {
    private val map = LinkedHashMap<K, V>()

    override val size: Int get() = map.size
    override fun containsKey(key: K): Boolean = map.containsKey(key)

    override fun get(key: K): V? {
        if (!map.containsKey(key)) return null
        @Suppress("UNCHECKED_CAST")
        val value = map.remove(key) as V
        map[key] = value
        return value
    }

    override fun put(key: K, value: V): V? {
        val old = map.remove(key)
        map[key] = value
        while (map.size > maxSize) map.remove(map.keys.first())
        return old
    }

    override fun remove(key: K): V? = map.remove(key)

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>> get() = map.entries
}
