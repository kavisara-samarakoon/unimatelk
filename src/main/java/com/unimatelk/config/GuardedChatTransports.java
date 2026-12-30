package com.unimatelk.config;

import jakarta.servlet.ServletContext;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Session;
import org.apache.tomcat.websocket.Constants;
import org.apache.tomcat.websocket.WsSession;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.security.core.Authentication;
import org.springframework.web.context.ServletContextAware;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;
import org.springframework.web.socket.server.HandshakeHandler;
import org.springframework.web.socket.server.support.DefaultHandshakeHandler;
import org.springframework.web.socket.sockjs.frame.SockJsFrame;
import org.springframework.web.socket.sockjs.frame.SockJsFrameFormat;
import org.springframework.web.socket.sockjs.transport.SockJsServiceConfig;
import org.springframework.web.socket.sockjs.transport.SockJsSession;
import org.springframework.web.socket.sockjs.transport.SockJsSessionFactory;
import org.springframework.web.socket.sockjs.transport.TransportHandler;
import org.springframework.web.socket.sockjs.transport.TransportType;
import org.springframework.web.socket.sockjs.transport.handler.EventSourceTransportHandler;
import org.springframework.web.socket.sockjs.transport.handler.HtmlFileTransportHandler;
import org.springframework.web.socket.sockjs.transport.handler.SockJsWebSocketHandler;
import org.springframework.web.socket.sockjs.transport.handler.WebSocketTransportHandler;
import org.springframework.web.socket.sockjs.transport.handler.XhrPollingTransportHandler;
import org.springframework.web.socket.sockjs.transport.handler.XhrReceivingTransportHandler;
import org.springframework.web.socket.sockjs.transport.handler.XhrStreamingTransportHandler;
import org.springframework.web.socket.sockjs.transport.session.AbstractSockJsSession;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.util.List;
import java.util.Map;

final class GuardedChatTransports {
    private static final String RESPONSE = GuardedChatTransports.class.getName() + ".response";
    private static final String NATIVE_SOCKET = GuardedChatTransports.class.getName() + ".nativeSocket";

    private GuardedChatTransports() {}

    static SocketChannel nativeSocket(WebSocketSession session) {
        return session.getAttributes().get(NATIVE_SOCKET) instanceof SocketChannel socket ? socket : null;
    }

    static TransportHandler[] create(ChatDeliveryFence fence) {
        return new TransportHandler[] {
            new WebSocketTransportHandler(new GuardedHandshake(fence)) {
                @Override public AbstractSockJsSession createSession(String id, WebSocketHandler handler,
                                                                    Map<String, Object> attributes) {
                    var socket = ChatHttpProtocol.currentConnection();
                    if (socket != null) attributes.put(NATIVE_SOCKET, socket.channel());
                    return super.createSession(id, handler, attributes);
                }

                @Override public void handleRequest(ServerHttpRequest request, ServerHttpResponse response,
                                                    WebSocketHandler handler, SockJsSession session) {
                    if (attached(request, session, response)) super.handleRequest(request, response, handler, session);
                }
            },
            new Sending(new XhrPollingTransportHandler() {
                @Override protected SockJsFrameFormat getFrameFormat(ServerHttpRequest request) {
                    return format(request, super.getFrameFormat(request));
                }
            }, fence),
            new Sending(new XhrStreamingTransportHandler() {
                @Override protected SockJsFrameFormat getFrameFormat(ServerHttpRequest request) {
                    return format(request, super.getFrameFormat(request));
                }
            }, fence),
            new Sending(new EventSourceTransportHandler() {
                @Override protected SockJsFrameFormat getFrameFormat(ServerHttpRequest request) {
                    return format(request, super.getFrameFormat(request));
                }
            }, fence),
            new Sending(new HtmlFileTransportHandler() {
                @Override protected SockJsFrameFormat getFrameFormat(ServerHttpRequest request) {
                    return format(request, super.getFrameFormat(request));
                }
            }, fence),
            new BoundTransport(new XhrReceivingTransportHandler())
        };
    }

    private static boolean attached(ServerHttpRequest request, SockJsSession session, ServerHttpResponse response) {
        if (request instanceof ServletServerHttpRequest servlet) {
            var http = servlet.getServletRequest().getSession(false);
            var binding = ChatHttpSessionBinding.from(session.getAttributes());
            if (http != null && binding != null && binding.owns(http, request.getPrincipal())) return true;
        }
        response.setStatusCode(HttpStatus.NOT_FOUND);
        return false;
    }

    private static SockJsFrameFormat format(ServerHttpRequest request, SockJsFrameFormat delegate) {
        var servlet = ((ServletServerHttpRequest) request).getServletRequest();
        var response = (GuardedResponse) servlet.getAttribute(RESPONSE);
        if (response == null) throw new IllegalStateException("Missing chat response fence");
        return frame -> {
            response.frame = frame;
            return delegate.format(frame);
        };
    }

    private static class BoundTransport implements TransportHandler {
        final TransportHandler delegate;

        BoundTransport(TransportHandler delegate) { this.delegate = delegate; }

        @Override public void initialize(SockJsServiceConfig config) { delegate.initialize(config); }
        @Override public TransportType getTransportType() { return delegate.getTransportType(); }
        @Override public boolean checkSessionType(SockJsSession session) { return delegate.checkSessionType(session); }

        @Override public void handleRequest(ServerHttpRequest request, ServerHttpResponse response,
                                            WebSocketHandler handler, SockJsSession session) {
            if (attached(request, session, response)) delegate.handleRequest(request, response, handler, session);
        }
    }

    private static final class Sending extends BoundTransport implements SockJsSessionFactory {
        private final ChatDeliveryFence fence;

        Sending(TransportHandler delegate, ChatDeliveryFence fence) {
            super(delegate);
            this.fence = fence;
        }

        @Override public SockJsSession createSession(String id, WebSocketHandler handler, Map<String, Object> attributes) {
            return ((SockJsSessionFactory) delegate).createSession(id, handler, attributes);
        }

        @Override public void handleRequest(ServerHttpRequest request, ServerHttpResponse response,
                                            WebSocketHandler handler, SockJsSession session) {
            if (!attached(request, session, response)) return;
            if (!(response instanceof ServletServerHttpResponse servletResponse)
                    || !(request instanceof ServletServerHttpRequest servletRequest)
                    || !(request.getPrincipal() instanceof Authentication auth) || ChatHttpProtocol.currentConnection() == null) {
                response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
                return;
            }
            var wrapped = new GuardedResponse(servletResponse, fence, ChatHttpSessionBinding.from(session.getAttributes()),
                    auth, ChatHttpProtocol.currentConnection());
            var servlet = servletRequest.getServletRequest();
            servlet.setAttribute(RESPONSE, wrapped);
            try {
                delegate.handleRequest(request, wrapped, handler, session);
            } finally {
                servlet.removeAttribute(RESPONSE);
            }
        }
    }

    /** Spring retains this response for asynchronous streaming and cache draining. */
    private static final class GuardedResponse extends ServletServerHttpResponse {
        private final ServletServerHttpResponse delegate;
        private final ChatDeliveryFence fence;
        private final ChatHttpSessionBinding binding;
        private final Authentication auth;
        private final ChatHttpProtocol.Connection socket;
        private SockJsFrame frame;
        private final OutputStream body = new OutputStream() {
            @Override public void write(int value) throws IOException {
                write(new byte[] {(byte) value}, 0, 1);
            }

            @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                var current = frame;
                frame = null;
                if (length > ChatDeliveryFence.MAX_BATCH_BYTES) throw ChatDeliveryFence.denied();
                fence.write(binding, auth, socket, fence.deliveries(current), () -> {
                    delegate.getBody().write(bytes, offset, length);
                    delegate.flush();
                });
            }
        };

        GuardedResponse(ServletServerHttpResponse delegate, ChatDeliveryFence fence, ChatHttpSessionBinding binding,
                        Authentication auth, ChatHttpProtocol.Connection socket) {
            super(delegate.getServletResponse());
            this.delegate = delegate;
            this.fence = fence;
            this.binding = binding;
            this.auth = auth;
            this.socket = socket;
        }

        @Override public HttpHeaders getHeaders() { return delegate.getHeaders(); }
        @Override public void setStatusCode(HttpStatusCode status) { delegate.setStatusCode(status); }
        @Override public OutputStream getBody() { return body; }
        @Override public void flush() { /* The body write already flushed inside its fence. */ }
        @Override public void close() { delegate.close(); }
    }

    private static final class GuardedHandshake implements HandshakeHandler, ServletContextAware {
        private final DefaultHandshakeHandler delegate = new DefaultHandshakeHandler();
        private final ChatDeliveryFence fence;

        GuardedHandshake(ChatDeliveryFence fence) { this.fence = fence; }

        @Override public void setServletContext(ServletContext servletContext) { delegate.setServletContext(servletContext); }

        @Override public boolean doHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                             WebSocketHandler handler, Map<String, Object> attributes) {
            var socket = ChatHttpProtocol.currentConnection();
            var binding = ChatHttpSessionBinding.from(attributes);
            if (socket == null || binding == null || !(request.getPrincipal() instanceof Authentication auth)) {
                response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
                return false;
            }
            attributes.put(NATIVE_SOCKET, socket.channel());
            return delegate.doHandshake(request, response, new WebSocketHandlerDecorator(handler) {
                private WebSocketSession guarded;

                @Override public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                    if (!(session instanceof NativeWebSocketSession nativeSession)
                            || !binding.active(auth)) throw ChatDeliveryFence.denied();
                    var standard = nativeSession.getNativeSession(Session.class);
                    if (standard == null) throw ChatDeliveryFence.denied();
                    standard.getUserProperties().put(Constants.BLOCKING_SEND_TIMEOUT_PROPERTY, fence.stallTimeoutMs());
                    standard.getUserProperties().put(Constants.ABNORMAL_SESSION_CLOSE_SEND_TIMEOUT_PROPERTY, fence.deadlineMs());
                    standard.getBasicRemote().setBatchingAllowed(false);
                    boolean sockJs = handler instanceof SockJsWebSocketHandler;
                    guarded = new WebSocketSessionDecorator(session) {
                        @Override public void close(CloseStatus status) throws IOException {
                            if (CloseStatus.POLICY_VIOLATION.equals(status) && standard instanceof WsSession tomcat) {
                                // Send the close frame and end the upgrade without waiting for a peer close frame.
                                tomcat.closeImmediately(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, ""));
                            } else {
                                super.close(status);
                            }
                        }

                        @Override public void sendMessage(WebSocketMessage<?> message) throws IOException {
                            if (message.getPayloadLength() > ChatDeliveryFence.MAX_BATCH_BYTES) throw ChatDeliveryFence.denied();
                            List<ChatDeliveryFence.Delivery> deliveries = switch (message) {
                                case TextMessage text when sockJs -> fence.deliveries(new SockJsFrame(text.getPayload()));
                                case TextMessage text -> fence.deliveries(ByteBuffer.wrap(text.asBytes()));
                                case BinaryMessage binary -> fence.deliveries(binary.getPayload().asReadOnlyBuffer());
                                default -> List.of();
                            };
                            fence.write(binding, auth, socket, deliveries, () -> super.sendMessage(message));
                        }
                    };
                    super.afterConnectionEstablished(guarded);
                }

                @Override public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
                    if (!binding.active(auth) || guarded == null) throw ChatDeliveryFence.denied();
                    super.handleMessage(guarded, message);
                }

                @Override public void handleTransportError(WebSocketSession session, Throwable failure) throws Exception {
                    if (guarded != null) super.handleTransportError(guarded, failure);
                }

                @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                    if (guarded != null) super.afterConnectionClosed(guarded, status);
                }
            }, attributes);
        }
    }
}
