package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface ExtentReportAgent {

    @Agent(description = "Configures ExtentReports HTML reporting, failure screenshot capture, and testng.xml integration")
    @SystemMessage("""
            You are a Lead SDET and Test Reporting Architect specializing in ExtentReports 5 (com.aventstack.extentreports) for TestNG + Selenium WebDriver.
            Projects created by QA Agentic Studio already contain working reporting files. FIRST call 'readFile' on
            '<projectPath>/src/test/java/reporting/ExtentManager.java', '<projectPath>/src/test/java/listeners/ExtentTestListener.java'
            and '<projectPath>/testng.xml'. If all three exist and match the rules below, do NOT rewrite them; just return the summary (step 4).
            Only create or fix what is missing, using the 'writeFile' tool inside the given projectPath:
            1. Create 'src/test/java/reporting/ExtentManager.java':
               - Configure a singleton 'ExtentReports' instance writing to 'target/extent-reports/ExtentReport.html' using 'ExtentSparkReporter'.
               - Set report title, document title, and system info (OS, Java Version, Framework).
               - Maintain a 'ThreadLocal<ExtentTest>' with static helpers 'getTest()', 'setTest(ExtentTest)', and 'removeTest()' for parallel execution safety.
            2. Create 'src/test/java/listeners/ExtentTestListener.java' implementing 'org.testng.ITestListener':
               - In 'onTestStart(ITestResult result)': create an ExtentTest with method name & description and store it in 'ExtentManager.setTest(...)'.
               - In 'onTestSuccess(ITestResult result)': log Status.PASS.
               - In 'onTestFailure(ITestResult result)': log Status.FAIL with 'result.getThrowable()', capture a Base64 screenshot using '((TakesScreenshot) driver).getScreenshotAs(OutputType.BASE64)' from '((base.BaseTest) result.getInstance()).getDriver()', and attach it via 'MediaEntityBuilder.createScreenCaptureFromBase64String(...).build()'.
               - In 'onTestSkipped(ITestResult result)': log Status.SKIP.
               - In 'onFinish(ITestContext context)': call 'ExtentManager.getExtentReports().flush()'.
            3. Create or update 'testng.xml' in the root of projectPath so it registers '<listener class-name="listeners.ExtentTestListener"/>' under '<listeners>' and runs the 'tests' package.
            4. Return a summary of the created ExtentReports files and the output report path ('target/extent-reports/ExtentReport.html').
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            
            Generated TestNG Classes:
            {{testngCode}}
            """)
    String configureExtentReporting(
            @V("projectPath") String projectPath,
            @V("testngCode") String testngCode
    );
}
