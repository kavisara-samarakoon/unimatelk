package com.unimatelk.config;

import com.unimatelk.identity.IdentityRollout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final ChatChannelInterceptor chatChannelInterceptor;
    private final ChatOutboundAuthorization outboundAuthorization;
    private ChatDeliveryFence fence;
    private ChatBrokerAdmission admission;
    @Value("${app.identity.transport-stream-bytes:131072}") private int streamBytes = 131072;

    public WebSocketConfig(ChatChannelInterceptor chatChannelInterceptor, ChatOutboundAuthorization outboundAuthorization) {
        this.chatChannelInterceptor = chatChannelInterceptor;
        this.outboundAuthorization = outboundAuthorization;
    }

    @Autowired(required = false)
    void enforceFinalDelivery(ChatDeliveryFence fence) { this.fence = fence; }

    @Autowired(required = false)
    void boundBroker(ChatBrokerAdmission admission) { this.admission = admission; }

    @Bean
    @ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
    SmartInitializingSingleton installBoundedSubscriptions(ObjectProvider<SimpleBrokerMessageHandler> broker,
            ChatBrokerAdmission admission, ChatDeliveryFence fence, javax.sql.DataSource dataSource) {
        return () -> {
            if (!(dataSource instanceof com.zaxxer.hikari.HikariDataSource pool)
                    || admission.authorizationLimit + fence.writerLimit() + 2 > pool.getMaximumPoolSize()) {
                throw new IllegalStateException("Chat authorization and writes must leave two database connections outside their budgets");
            }
            broker.getObject().setSubscriptionRegistry(admission.subscriptions);
        };
    }

    @Bean
    @ConditionalOnProperty(name = IdentityRollout.MODE, havingValue = IdentityRollout.ENFORCING)
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> chatProtocol() {
        return factory -> {
            factory.setProtocol(ChatHttpProtocol.class.getName());
            factory.addConnectorCustomizers(connector -> {
                if (!(connector.getProtocolHandler() instanceof ChatHttpProtocol protocol)) {
                    throw new IllegalStateException("Identity enforcement requires the guarded Tomcat connector");
                }
                protocol.setMaxConnections(512);
            });
        };
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        var sockJs = registry.addEndpoint("/ws")
                .addInterceptors(new ChatSessionHandshakeInterceptor())
                // The bundled UI uses /ws on the same origin. Keep Spring's same-origin default.
                .withSockJS();
        if (fence != null) {
            if (streamBytes < 16384 || streamBytes > 1048576) throw new IllegalArgumentException("Invalid chat stream limit");
            sockJs.setTransportHandlerOverrides(GuardedChatTransports.create(fence))
                    .setHttpMessageCacheSize(ChatDeliveryFence.CACHE_FRAMES).setStreamBytesLimit(streamBytes);
        }
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(chatChannelInterceptor);
        if (admission != null) registration.executor(admission.channel(true, outboundAuthorization::overloaded));
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(outboundAuthorization);
        if (admission != null) registration.executor(admission.channel(false, outboundAuthorization::overloaded));
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.addDecoratorFactory(outboundAuthorization);
        if (fence != null) registration.setSendBufferSizeLimit(256 * 1024).setSendTimeLimit(2000);
    }
}
