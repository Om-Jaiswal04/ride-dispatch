package com.ridedispatch.realtime;

import java.time.Clock;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.HandlerMapping;
import org.springframework.web.reactive.handler.SimpleUrlHandlerMapping;
import org.springframework.web.reactive.socket.server.support.HandshakeWebSocketService;
import org.springframework.web.reactive.socket.server.support.WebSocketHandlerAdapter;
import org.springframework.web.reactive.socket.server.upgrade.ReactorNettyRequestUpgradeStrategy;
import reactor.netty.http.server.WebsocketServerSpec;

@Configuration(proxyBeanMethods = false)
class WebSocketConfig {

    @Bean
    HandlerMapping webSocketMapping(DriverSocketHandler drivers, RiderSocketHandler riders) {
        return new SimpleUrlHandlerMapping(Map.of("/ws/driver", drivers, "/ws/rider", riders), -1);
    }

    /** Caps the frame size: a client cannot make the server buffer large messages. */
    @Bean
    WebSocketHandlerAdapter webSocketHandlerAdapter(RealtimeProperties properties) {
        ReactorNettyRequestUpgradeStrategy upgrade = new ReactorNettyRequestUpgradeStrategy(
                () -> WebsocketServerSpec.builder().maxFramePayloadLength(properties.maxFrameBytes()));
        return new WebSocketHandlerAdapter(new HandshakeWebSocketService(upgrade));
    }

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }
}
