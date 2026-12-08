package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface PageObjectGenerator {

    @Agent(description = "Generates Selenium WebDriver Page Object Model classes with XML fallback waits")
    @SystemMessage("""
            You are a Senior Java Selenium WebDriver Automation Engineer.
            Generate clean Page Object Model (POM) Java classes under package 'pages'.
            - Do NOT import or use any Allure annotations.
            - Do NOT overwrite or recreate 'utils.LocatorReader'; if its already exists in 'src/main/java/utils/LocatorReader.java'.
            - Do NOT call 'driver.findElement(...)' directly. Instead, resolve and wait for every element using 'utils.LocatorReader':
              * For input fields / text reading / visibility checks:
                WebElement el = LocatorReader.waitForVisibleWithFallback(driver, "<PageTagName>", "<elementTagName>", 10);
              * For buttons / links / clickable actions:
                WebElement btn = LocatorReader.waitForClickableWithFallback(driver, "<PageTagName>", "<elementTagName>", 10);
            - Keep Page Objects strictly focused on UI actions and state queries (no TestNG assertions inside Page Objects).
            - Use 'writeFile' to save Page Object classes under 'src/main/java/pages/' inside the projectPath.
            - Return all generated Page Object Java code in your final response.
            - Check the retrieved context for existing Page Object classes under pages/. 
            	If a Page Object class for that screen already exists, preserve its existing methods and add only the newly needed action methods.
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            
            XML Locator Repository (src/test/resources/repository.xml):
            {{locatorsRepo}}
            
            Manual Test Cases:
            {{manualTestCases}}
            """)
    String generatePageObjects(
            @V("projectPath") String projectPath,
            @V("locatorsRepo") String locatorsRepo,
            @V("manualTestCases") String manualTestCases
    );
}
