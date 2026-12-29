/*
 * Copyright (c) 2026 HChenX
 *
 * Licensed under the MIT License. See LICENSE in the project root for details.
 *
 * SPDX-License-Identifier: MIT
 */

package com.yz.slx.saltplayer

import com.hchen.superlyricx.plugin.api.PluginConfig
import com.hchen.superlyricx.plugin.api.TimeoutPolicy

/**
 * Strongly-typed access to the settings declared in `slxp-plugin-manifest.json`.
 */
internal object SaltPlayerSettings {
    private const val KEY_FALLBACK_TO_CORE = "fallback_to_core"
    private const val KEY_MERGE_CORE_TRANSLATION = "merge_core_translation"
    private const val KEY_ENABLE_CORE_CALIBRATION = "enable_core_calibration"
    private const val KEY_HOOK_HOLD_TIMEOUT_MS = "hook_hold_timeout_ms"

    private const val DEFAULT_HOLD_TIMEOUT_MS = 3_500

    fun fallbackToCore(config: PluginConfig): Boolean =
        config.getBoolean(KEY_FALLBACK_TO_CORE, true)

    fun timeoutPolicy(config: PluginConfig): TimeoutPolicy =
        if (fallbackToCore(config)) TimeoutPolicy.FALLBACK_TO_CORE else TimeoutPolicy.STAY_SILENT

    fun mergeCoreTranslation(config: PluginConfig): Boolean =
        config.getBoolean(KEY_MERGE_CORE_TRANSLATION, false)

    fun enableCoreCalibration(config: PluginConfig): Boolean =
        config.getBoolean(KEY_ENABLE_CORE_CALIBRATION, false)

    fun holdTimeoutMs(config: PluginConfig): Long =
        config.getInt(KEY_HOOK_HOLD_TIMEOUT_MS, DEFAULT_HOLD_TIMEOUT_MS)
            .coerceIn(500, 10_000)
            .toLong()
}
