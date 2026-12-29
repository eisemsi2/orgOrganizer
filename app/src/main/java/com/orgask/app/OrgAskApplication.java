package com.orgask.app;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class OrgAskApplication {

    public static void main(String[] args) {
        if (OrgCommand.isMeant(args)) {
            // UTF-8 whatever the machine's language settings are: a container has none, and names aren't always ASCII.
            PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
            System.exit(OrgCommand.run(List.of(args), System.in, out));
        }
        SpringApplication.run(OrgAskApplication.class, args);
    }
}
