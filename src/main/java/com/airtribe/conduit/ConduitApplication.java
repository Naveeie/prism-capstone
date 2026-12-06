package com.airtribe.conduit;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

// The starting point of the app. Running main() starts the web server.
// @SpringBootApplication tells Spring to scan this package and its sub-packages
// for controllers, services, and configuration classes.
// @ConfigurationPropertiesScan finds the settings classes, such as RoutingProperties.
@SpringBootApplication
@ConfigurationPropertiesScan
public class ConduitApplication {

    public static void main(String[] args) {
        SpringApplication.run(ConduitApplication.class, args);
    }
}
