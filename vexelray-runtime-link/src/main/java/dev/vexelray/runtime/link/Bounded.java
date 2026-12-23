package dev.vexelray.runtime.link;

import sibarum.elektro.queue.message.PeerId;
import sibarum.elektro.queue.transport.FrameListener;
import sibarum.elektro.queue.transport.PeerListener;
import sibarum.elektro.queue.transport.Transport;

import java.nio.ByteBuffer;
import java.util.concurrent.CompletionStage;

/**
 * A transport that refuses, as it is sent, a frame larger than {@link Link#MAX_FRAME} (the engine's G4): elektro-Q's
 * socket transports take at most that, and a receiver given a larger one drops the connection, so the sender is told
 * instead and the link stays up.
 */
final class Bounded implements Transport {

    /** A frame over {@link Link#MAX_FRAME}, refused before it is sent. */
    static final class TooLarge extends RuntimeException {
        TooLarge(int bytes) {
            super("a message of " + bytes + " bytes is larger than a link sends in one frame, " + Link.MAX_FRAME
                    + " bytes");
        }
    }

    private final Transport raw;

    Bounded(Transport raw) {
        this.raw = raw;
    }

    @Override
    public CompletionStage<Void> start() {
        return raw.start();
    }

    @Override
    public void send(PeerId destination, ByteBuffer frame) {
        if (frame.remaining() > Link.MAX_FRAME) {
            throw new TooLarge(frame.remaining());
        }
        raw.send(destination, frame);
    }

    @Override
    public void onFrame(FrameListener listener) {
        raw.onFrame(listener);
    }

    @Override
    public void onPeer(PeerListener listener) {
        raw.onPeer(listener);
    }

    @Override
    public void disconnect(PeerId peer) {
        raw.disconnect(peer);
    }

    @Override
    public void stopAccepting() {
        raw.stopAccepting();
    }

    @Override
    public void close() {
        raw.close();
    }
}
