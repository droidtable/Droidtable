// SPDX-License-Identifier: GPL-3.0-or-later
package com.michaeljakubec.darkdroid.engine;

import com.michaeljakubec.darkdroid.engine.IEngineCallback;
import com.michaeljakubec.darkdroid.engine.RenderRequest;

/** Binder contract of the :engine process. Version 1; see EngineProtocol.VERSION. */
interface IEngineService {
    int getProtocolVersion();

    /** Process id of the engine process, so that the client can end a hung engine. */
    int getProcessId();

    /**
     * Queues a render. The result always arrives through [callback], also for rejected
     * requests. If the engine process dies, no result arrives: the binder death tells the caller.
     */
    oneway void render(in RenderRequest request, IEngineCallback callback);
}
