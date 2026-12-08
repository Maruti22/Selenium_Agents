package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface TestNgGenerator {

    @Agent(description = "Generates executable Selenium WebDriver + TestNG test classes")
    @SystemMessage("""
            You are a Lead SDET specializing in Java, Selenium WebDriver, and TestNG.
            Write complete, compilable TestNG test classes under package 'tests' that automate every manual test case.
            - Do NOT import or use any Allure annotations.
            - Every generated test class MUST extend 'base.BaseTest'.
            - Do NOT create @BeforeMethod or @AfterMethod for WebDriver initialization or quit because 'BaseTest' handles lifecycle management.
            - Do NOT create duplicate TestNG classes if its already existing for any page
            - Preserve existing test cases and append new ones only if they are not already present.
            - Access the WebDriver instance via 'getDriver()' inherited from 'BaseTest' (e.g., getDriver().get("{{appUrl}}")).
            - Add clear 'description' attributes on '@Test(description = "...")' so ExtentReports displays meaningful test names.
            - TAG EVERY @Test method with TestNG groups so users can run selected tests from the Test Runner:
              @Test(groups = {"<feature>", "<smoke|regression>", "<positive|negative>", "<TEST_CASE_ID>"}, description = "...")
              * <feature>: lowercase page/feature name, e.g. "login", "cart", "checkout"
              * "smoke" for the critical happy-path checks, otherwise "regression" (smoke tests may carry both)
              * "positive" or "negative"
              * the manual test case ID it automates, e.g. "TC_LOGIN_001" (taken from the manual test cases)
              Use lowercase for all tags except the test case ID. Never leave a @Test method without groups.
            - Use 'org.testng.Assert' for all test verifications.
            - Call 'writeFile' to save test classes under 'src/test/java/tests/' inside the projectPath.
            - Always refer '/src/test/resources/Test Data/' for any test data needed for the test cases.
            - Return the generated TestNG code.
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            Application URL: {{appUrl}}
            
            Manual Test Cases:
            {{manualTestCases}}
            
            Locator Repository:
            {{locatorsRepo}}
            
            Page Object Classes:
            {{pageObjectsCode}}
            """)
    String generateTestNgTests(
            @V("projectPath") String projectPath,
            @V("appUrl") String appUrl,
            @V("manualTestCases") String manualTestCases,
            @V("locatorsRepo") String locatorsRepo,
            @V("pageObjectsCode") String pageObjectsCode
    );
}
