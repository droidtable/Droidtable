// SPDX-License-Identifier: GPL-3.0-or-later
package droidtable.engine;

import droidtable.engine.EngineResult;

oneway interface IEngineCallback {
    void onResult(in EngineResult result);
}
