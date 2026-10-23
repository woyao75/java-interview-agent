package com.example.agent.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "debug", ignoreUnknownFields = false)
public class DebugProperties {
    private boolean apiEnabled = false;
}
