package com.framework.tools;

import com.microsoft.playwright.*;
import com.microsoft.playwright.options.LoadState;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.util.Arrays;
import java.util.List;

public class PlaywrightDomTool {

    @Tool("Navigates to a single public web page URL using Playwright and extracts the cleaned interactive HTML DOM")
    public String fetchLivePageDom(@P("Full URL of the public web page to inspect") String url) {
        AgentActivityLog.log("Tool fetchLivePageDom: " + url);
        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true))) {

            Page page = browser.newPage();
            page.navigate(url);
            page.waitForLoadState(LoadState.NETWORKIDLE);
            return extractCleanDom(page, url, 25000);

        } catch (Exception e) {
            return "Failed to fetch DOM from " + url + ": " + e.getMessage();
        }
    }

    @Tool("Logs into a web application first, then navigates through one or more authenticated URLs (comma-separated) to extract the cleaned HTML DOM of protected pages behind login")
    public String fetchAuthenticatedPagesDom(
            @P("Login page URL, e.g., https://example.com") String loginUrl,
            @P("Username or email for login") String username,
            @P("Password for login") String password,
            @P("Comma-separated list of protected page URLs to inspect after login, e.g., https://example.com") String targetUrlsCsv) {
        AgentActivityLog.log("Tool fetchAuthenticatedPagesDom: " + loginUrl + " -> " + targetUrlsCsv);

        try (Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true))) {

            BrowserContext context = browser.newContext();
            Page page = context.newPage();

            // 1. Navigate to Login Page and capture its DOM first
            page.navigate(loginUrl);
            page.waitForLoadState(LoadState.NETWORKIDLE);

            StringBuilder combinedReport = new StringBuilder();
            combinedReport.append(extractCleanDom(page, loginUrl + " (Login Page)", 12000)).append("\n\n");

            // 2. Auto-detect standard username/email, password, and submit button fields
            Locator userField = page.locator("input[type='email'], input[type='text'], input[name*='user' i], input[id*='user' i], input[name*='email' i]").first();
            Locator passField = page.locator("input[type='password']").first();
            Locator submitBtn = page.locator("button[type='submit'], input[type='submit'], button:has-text('Sign in'), button:has-text('Log in'), button:has-text('Login')").first();

            userField.fill(username);
            passField.fill(password);
            submitBtn.click();

            // Wait for post-login navigation/network settle
            page.waitForLoadState(LoadState.NETWORKIDLE);
            page.waitForTimeout(1500); // Extra buffer for SPA client-side redirects

            // 3. Visit each protected page using the authenticated BrowserContext session
            List<String> targetUrls = Arrays.stream(targetUrlsCsv.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();

            for (String targetUrl : targetUrls) {
                if (!page.url().equalsIgnoreCase(targetUrl)) {
                    page.navigate(targetUrl);
                    page.waitForLoadState(LoadState.NETWORKIDLE);
                    page.waitForTimeout(1000);
                }
                combinedReport.append(extractCleanDom(page, targetUrl + " (Authenticated Page)", 15000)).append("\n\n");
            }

            return combinedReport.toString();

        } catch (Exception e) {
            return "Failed during authenticated DOM fetch: " + e.getMessage();
        }
    }

    private String extractCleanDom(Page page, String label, int maxChars) {
        String cleanedDom = (String) page.evaluate("""
            () => {
                const clone = document.body.cloneNode(true);
                clone.querySelectorAll('script, style, svg, noscript, iframe, link, meta').forEach(el => el.remove());
                return clone.innerHTML.replace(/\\s+/g, ' ').trim();
            }
        """);

        if (cleanedDom.length() > maxChars) {
            cleanedDom = cleanedDom.substring(0, maxChars) + "... [TRUNCATED]";
        }
        return "=== DOM FOR: " + label + " (Actual URL: " + page.url() + ") ===\n" + cleanedDom;
    }
}
