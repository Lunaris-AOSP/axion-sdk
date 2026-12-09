/*
 * Copyright (C) 2025-2026 AxionOS
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.axion.blur.data.repository

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import com.android.axion.blur.AxBlurProperties
import com.android.axion.blur.R
import com.android.axion.blur.model.AxBackdropBlurSettingsSpec
import com.android.axion.blur.model.AxBackdropBlurSettingsSubscription
import com.android.axion.kotlin.settings.SettingsFlow
import com.android.axion.kotlin.settings.SettingsType
import com.android.internal.graphics.drawable.AxBlurCustomization

internal class AxBackdropBlurSettingsRepository(
    context: Context,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private val appContext = context.applicationContext ?: context
    private val resolver = appContext.contentResolver
    private val globalSettings = SettingsFlow(resolver, SettingsType.GLOBAL, handler = handler)
    private val secureSettings = SettingsFlow(
        resolver,
        SettingsType.SECURE,
        currentUserId(),
        handler,
    )

    private val systemSettings = SettingsFlow(
        resolver,
        SettingsType.SYSTEM,
        currentUserId(),
        handler,
    )

    fun globalBlurEnabled(): Boolean {
        return globalSettings.getInt(
            Settings.Global.DISABLE_WINDOW_BLURS,
            if (AxBlurProperties.defaultGlobalBlurEnabled) 0 else 1,
        ) == 0
    }

    fun settingEnabled(spec: AxBackdropBlurSettingsSpec): Boolean {
        val key = spec.enabledKey ?: return true
        return enabledSettings(spec).getInt(key, if (spec.defaultEnabled) 1 else 0) != 0
    }

    private fun enabledSettings(spec: AxBackdropBlurSettingsSpec): SettingsFlow {
        return when (spec.enabledSettingsType) {
            SettingsType.SYSTEM -> systemSettings
            SettingsType.SECURE -> secureSettings
            SettingsType.GLOBAL -> globalSettings
        }
    }

    fun secureFloat(key: String, default: Float): Float {
        return secureSettings.getFloat(key, default)
    }

    fun createSubscription(
        spec: AxBackdropBlurSettingsSpec,
        observeCustomization: Boolean,
        onSettingsChanged: () -> Unit,
    ): AxBackdropBlurSettingsSubscription {
        return SharedSettingsSubscription(
            resolver = resolver,
            uris = uris(spec),
            customization = if (observeCustomization) AxBlurCustomization.getInstance(appContext) else null,
            handler = handler,
            onSettingsChanged = onSettingsChanged,
        )
    }

    private fun uris(spec: AxBackdropBlurSettingsSpec): List<Uri> {
        return buildList {
            add(globalSettings.getUri(Settings.Global.DISABLE_WINDOW_BLURS))
            spec.enabledKey?.let { add(enabledSettings(spec).getUri(it)) }
            add(secureSettings.getUri(spec.radiusKey))
        }.distinct()
    }

    private class SharedSettingsSubscription(
        private val resolver: ContentResolver,
        private val uris: List<Uri>,
        private val customization: AxBlurCustomization?,
        private val handler: Handler,
        private val onSettingsChanged: () -> Unit,
    ) : AxBackdropBlurSettingsSubscription {
        private var started = false
        private val callback = Runnable {
            if (started) onSettingsChanged()
        }
        private val listener = Runnable {
            handler.removeCallbacks(callback)
            handler.post(callback)
        }

        override fun start() {
            if (started) return
            started = true
            customization?.addListener(listener)
            uris.forEach { SharedSettingsObservers.add(resolver, it, listener) }
        }

        override fun stop() {
            if (!started) return
            started = false
            customization?.removeListener(listener)
            uris.forEach { SharedSettingsObservers.remove(resolver, it, listener) }
            handler.removeCallbacks(callback)
        }
    }

    private object SharedSettingsObservers {
        private val entries = HashMap<Uri, Entry>()

        private class Entry {
            val listeners = LinkedHashSet<Runnable>()
            val observer = object : ContentObserver(null) {
                override fun onChange(selfChange: Boolean) {
                    val snapshot = synchronized(SharedSettingsObservers) { listeners.toTypedArray() }
                    snapshot.forEach { it.run() }
                }
            }
        }

        fun add(resolver: ContentResolver, uri: Uri, listener: Runnable) {
            synchronized(this) {
                val existing = entries[uri]
                if (existing != null) {
                    existing.listeners.add(listener)
                    return
                }
                val entry = Entry()
                try {
                    resolver.registerContentObserver(uri, false, entry.observer, UserHandle.myUserId())
                } catch (_: SecurityException) {
                    listener.run()
                    return
                }
                entry.listeners.add(listener)
                entries[uri] = entry
            }
        }

        fun remove(resolver: ContentResolver, uri: Uri, listener: Runnable) {
            synchronized(this) {
                val entry = entries[uri] ?: return
                if (!entry.listeners.remove(listener) || entry.listeners.isNotEmpty()) return
                entries.remove(uri)
                resolver.unregisterContentObserver(entry.observer)
            }
        }
    }

    companion object {
        fun maxBlurRadiusPx(context: Context): Float {
            return context.resources.getDimension(R.dimen.ax_backdrop_blur_radius)
        }

        private fun currentUserId(): Int {
            return UserHandle.myUserId()
        }
    }
}
