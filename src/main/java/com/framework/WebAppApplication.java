package com.framework;

import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;

import java.awt.Desktop;
import java.net.URI;

/**
 * QA Agentic Studio - standalone entry point.
 * Run:  java -jar qa-agentic-studio.jar
 * The UI opens in the default browser (http://localhost:8080). Set QA_STUDIO_PORT to change the port,
 * or QA_STUDIO_NO_BROWSER=true to stop the browser from opening.
 */
@SpringBootApplication
public class WebAppApplication {

    private final Environment env;

    public WebAppApplication(Environment env) {
        this.env = env;
    }

    public static void main(String[] args) {
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(WebAppApplication.class)
                .headless(false)   // needed to open the browser
                .run(args);
        ctx.registerShutdownHook();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void openBrowser() {
        String url = "http://localhost:" + env.getProperty("local.server.port", "8080");
        System.out.println();
        System.out.println("==========================================================");
        System.out.println("  QA Agentic Studio is running at: " + url);
        System.out.println("  Keep this window open. Close it (or Ctrl+C) to stop.");
        System.out.println("==========================================================");

        if ("true".equalsIgnoreCase(System.getenv("QA_STUDIO_NO_BROWSER"))) {
            return;
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI(url));
            } else if (System.getProperty("os.name").toLowerCase().contains("win")) {
                new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start();
            }
        } catch (Exception e) {
            System.out.println("  Open " + url + " in your browser.");
        }
    }
}
