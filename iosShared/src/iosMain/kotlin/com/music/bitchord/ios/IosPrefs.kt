package com.music.bitchord.ios

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import platform.Foundation.NSUserDefaults

/** Settings kept in NSUserDefaults: a StateFlow per setting, saved whenever it changes. */
object IosPrefs {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private fun key(name: String) = "settings.$name"

    fun bool(name: String, default: Boolean): MutableStateFlow<Boolean> {
        val stored = defaults.objectForKey(key(name))?.let { defaults.boolForKey(key(name)) } ?: default
        return MutableStateFlow(stored).also { flow ->
            scope.launch { flow.drop(1).collect { defaults.setBool(it, key(name)) } }
        }
    }

    fun int(name: String, default: Int): Int =
        defaults.objectForKey(key(name))?.let { defaults.integerForKey(key(name)).toInt() } ?: default

    fun putInt(name: String, value: Int) = defaults.setInteger(value.toLong(), key(name))

    fun string(name: String): String? = defaults.stringForKey(key(name))

    fun putString(name: String, value: String?) =
        if (value == null) defaults.removeObjectForKey(key(name)) else defaults.setObject(value, key(name))
}
