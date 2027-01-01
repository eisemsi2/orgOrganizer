package com.orgask.app;

import com.orgask.llm.OpenAiCompatibleLlmClient;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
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
        if (OrgCommand.isMeant(args) || ChartersCommand.isMeant(args) || CheckCommand.isMeant(args)) {
            // UTF-8 whatever the machine's language settings are: a container has none, and names aren't always ASCII.
            PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
            PrintStream messages = new PrintStream(new FileOutputStream(FileDescriptor.err), true, StandardCharsets.UTF_8);
            System.exit(CheckCommand.isMeant(args) ? CheckCommand.run(List.of(args), out, CheckCommand.Outside.real())
                    : OrgCommand.isMeant(args) ? OrgCommand.run(List.of(args), System.in, out)
                    : ChartersCommand.run(List.of(args), System.in, out, messages, System::getenv,
                            endpoint -> new OpenAiCompatibleLlmClient(endpoint, Duration.ofMinutes(2), 1)));
        }
        SpringApplication.run(OrgAskApplication.class, args);
    }
}
