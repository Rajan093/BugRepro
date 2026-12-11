package io.bugrepro.web;

import io.bugrepro.core.AppContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class WebConfig {

    @Bean
    public AppContext appContext() {
        AppContext app = new AppContext();
        app.store.failInterrupted();
        app.store.backfillFailures();
        return app;
    }
}
