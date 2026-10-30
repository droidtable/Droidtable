// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.engine;

import darkdroid.engine.ExportRequest;
import darkdroid.engine.IEngineCallback;
import darkdroid.engine.RenderRequest;
import darkdroid.engine.SidecarRequest;

/** Binder contract of the :engine process. Version 3; see EngineProtocol.VERSION. */
interface IEngineService {
    int getProtocolVersion();

    /** Process id of the engine process, so that the client can end a hung engine. */
    int getProcessId();

    /**
     * Queues a render. The result always arrives through [callback], also for rejected
     * requests. If the engine process dies, no result arrives: the binder death tells the caller.
     */
    oneway void render(in RenderRequest request, IEngineCallback callback);

    /**
     * Queues applying the request's edit and serializing a candidate sidecar into the request's
     * output descriptor. Same result and death semantics as [render]; outcome `no-changes` means
     * the edit equals the opened params and nothing was written.
     */
    oneway void writeSidecar(in SidecarRequest request, IEngineCallback callback);

    /** Queues an image export into the request's output descriptor. Same result and death semantics as [render]. */
    oneway void exportImage(in ExportRequest request, IEngineCallback callback);
}