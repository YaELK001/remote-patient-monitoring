package dev.rpm.streaming;

import jakarta.servlet.http.HttpSessionEvent;
import jakarta.servlet.http.HttpSessionListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@Profile("!demo")
@EnableWebSocket
class StreamConfiguration implements WebSocketConfigurer {
    private final RunStream stream;

    StreamConfiguration(RunStream stream) {
        this.stream = stream;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(stream, "/ws/v1/runs/{runId}").addInterceptors(stream);
    }

    @Bean
    HttpSessionListener closeSocketsOnLogout() {
        return new HttpSessionListener() {
            @Override
            public void sessionDestroyed(HttpSessionEvent event) {
                stream.closeSession(event.getSession().getId());
            }
        };
    }
}
