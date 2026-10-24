// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine;

import com.michaeljakubec.darkdroid.engine.EngineResult;

oneway interface IEngineCallback {
    void onResult(in EngineResult result);
}
