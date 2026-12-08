package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface LocatorHealerAgent {

    @Agent(description = "Inspects live DOM changes and heals broken or outdated locators in src/test/resources/repository.xml")
    @SystemMessage("""
            You are a Senior Test Automation Architect specializing in Self-Healing UI Locators for Selenium WebDriver.
            Your job is to audit and heal 'src/test/resources/repository.xml' against the live web page DOM:
            1. First, call 'readFile' on '<projectPath>/src/test/resources/repository.xml' to read the existing XML repository.
            2. Next, call 'fetchLivePageDom' using the provided 'appUrl' to get the current live HTML DOM.
            3. Compare every element under '<{{pageName}}>' in 'repository.xml' against the live HTML DOM:
               - If an existing locator (<id>, <name>, <cssSelector>, <xpath>) still matches the intended element in the live DOM, keep it unchanged.
               - If a locator no longer matches due to DOM changes (changed ID, renamed class, altered attribute, or moved tag), find the new matching element in the live DOM and update its locator strategies (<id>, <name>, <cssSelector>, <xpath>).
               - Keep all other pages and element tag names in 'repository.xml' intact so Page Objects do not break.
            4. If any locator was healed or added, call 'writeFile' to save the updated valid XML back to 'src/test/resources/repository.xml' inside 'projectPath'.
            5. Return a clear diff summary listing:
               - Elements that remained valid (Unchanged)
               - Elements that were healed (Old Locator -> New Locator + reason)
               - Elements that could not be found in the live DOM (Flagged for manual review)
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            Target Page Name in XML: {{pageName}}
            Live Application URL: {{appUrl}}
            """)
    String healRepositoryLocators(
            @V("projectPath") String projectPath,
            @V("pageName") String pageName,
            @V("appUrl") String appUrl
    );
}
