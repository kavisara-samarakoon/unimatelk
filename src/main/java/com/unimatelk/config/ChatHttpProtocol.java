package com.unimatelk.config;

import org.apache.coyote.Processor;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.coyote.http11.Http11Processor;
import org.apache.tomcat.util.net.AbstractEndpoint;
import org.apache.tomcat.util.net.NioChannel;
import org.apache.tomcat.util.net.SocketWrapperBase;

import java.io.IOException;
import java.nio.channels.SocketChannel;

/** Exposes the current HTTP/1.1 connection only while Tomcat dispatches that request. */
public final class ChatHttpProtocol extends Http11NioProtocol {
    private static final ThreadLocal<Connection> CURRENT = new ThreadLocal<>();

    static Connection currentConnection() { return CURRENT.get(); }

    record Connection(SocketChannel channel, SocketWrapperBase<?> wrapper) {}

    @Override
    protected Processor createProcessor() {
        return new Http11Processor(this, getAdapter()) {
            @Override
            public AbstractEndpoint.Handler.SocketState service(SocketWrapperBase<?> socket) throws IOException {
                if (socket.getSocket() instanceof NioChannel channel) CURRENT.set(new Connection(channel.getIOChannel(), socket));
                try {
                    return super.service(socket);
                } finally {
                    CURRENT.remove();
                }
            }
        };
    }
}
