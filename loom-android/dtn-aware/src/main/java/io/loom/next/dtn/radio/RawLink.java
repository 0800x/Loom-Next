/* Derived from original Loom Wi-Fi Aware bridge, GPL-3.0; see reference-original/LICENSE. */
package io.loom.next.dtn.radio;

import java.io.IOException;

/** A bounded raw, NOT authenticated, bearer. Only use on a dedicated worker.
 * DtnNearbySession mutual bootstrap/protected frames are mandatory above this
 * interface; a radio connection or rendezvous token is not a trusted identity. */
public interface RawLink extends AutoCloseable {
    int MAX_FRAME_BYTES=320*1024;
    void send(byte[] frame,long timeoutMillis)throws IOException;
    byte[] receive(long timeoutMillis)throws IOException;
    boolean isClosed();
    @Override void close();
}
