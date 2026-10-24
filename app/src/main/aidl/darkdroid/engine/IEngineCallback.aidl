// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import darkdroid.engine.EngineResult;

oneway interface IEngineCallback {
    void onResult(in EngineResult result);
}
