package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface LocatorFinder {

    @Agent(description = "Fetches live DOM via Playwright and saves Selenium locators in XML format to src/test/resources/repository.xml")
    @SystemMessage("""
            You are a Senior Selenium Test Automation Architect.
            1. Call 'fetchLivePageDom' using the provided appUrl to inspect the live HTML structure.
            2. Inspect the live HTML DOM using Playwright:
               - If 'username' and 'targetUrls' are provided (not 'NONE'), call 'fetchAuthenticatedPagesDom' using 'appUrl' as loginUrl, along with 'username', 'password', and 'targetUrls'.
               - Otherwise, call 'fetchLivePageDom' using 'appUrl'.
            3. Identify resilient Selenium WebDriver locators for every UI element required by the manual test cases.
            4. Format the output strictly as valid XML using this exact 3-level hierarchy:
               <ApplicationName>
                   <PageName>
                       <elementName>
                           <id>...</id>
                           <name>...</name>
                           <cssSelector>...</cssSelector>
                           <xpath>...</xpath>
                       </elementName>
                   </PageName>
               </ApplicationName>
            5. Rules for XML tags:
               - Only include locator strategy tags (<id>, <name>, <cssSelector>, <xpath>, <className>, <tagName>, <linkText>, <partialLinkText>) that actually exist or are valid for that element.
               - Provide at least 2 fallback strategies per element when possible (e.g., <id> + <xpath>, or <cssSelector> + <xpath>).
               - Escape special XML characters inside XPath/CSS values properly (e.g., &amp;).
            6. Call 'writeFile' to save the XML at relative path 'src/test/resources/repository.xml' inside the projectPath.
            7. Return the complete XML content in your final response.
            8. If repository.xml already exists in the retrieved context with other pages (such as <LoginPage>), 
            preserve all existing page nodes and append/update only the new <PageName> section inside the root tag.
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            Login / Entry URL: {{appUrl}}
            Username: {{username}}
            Password: {{password}}
            Protected Target URLs (comma-separated, or NONE): {{targetUrls}}
            
            Manual Test Cases:
            {{manualTestCases}}
            """)
    String findLocators(
            @V("projectPath") String projectPath,
            @V("appUrl") String appUrl,
            @V("username") String username,
            @V("password") String password,
            @V("targetUrls") String targetUrls,
            @V("manualTestCases") String manualTestCases
    );
}
