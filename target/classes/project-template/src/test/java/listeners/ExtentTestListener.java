package listeners;

import base.BaseTest;
import com.aventstack.extentreports.ExtentTest;
import com.aventstack.extentreports.MediaEntityBuilder;
import com.aventstack.extentreports.Status;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.testng.ITestContext;
import org.testng.ITestListener;
import org.testng.ITestResult;
import reporting.ExtentManager;

public class ExtentTestListener implements ITestListener {

    @Override
    public void onTestStart(ITestResult result) {
        String name = result.getMethod().getMethodName();
        String description = result.getMethod().getDescription();
        ExtentTest test = ExtentManager.getExtentReports()
                .createTest(name, description == null ? "" : description);
        ExtentManager.setTest(test);
    }

    @Override
    public void onTestSuccess(ITestResult result) {
        ExtentTest test = ExtentManager.getTest();
        if (test != null) {
            test.log(Status.PASS, "Test passed: " + result.getMethod().getMethodName());
        }
        ExtentManager.removeTest();
    }

    @Override
    public void onTestFailure(ITestResult result) {
        ExtentTest test = ExtentManager.getTest();
        if (test == null) {
            test = ExtentManager.getExtentReports().createTest(result.getMethod().getMethodName());
            ExtentManager.setTest(test);
        }
        test.log(Status.FAIL, result.getThrowable());

        try {
            Object instance = result.getInstance();
            if (instance instanceof BaseTest) {
                WebDriver driver = ((BaseTest) instance).getDriver();
                if (driver != null) {
                    String base64 = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BASE64);
                    test.fail("Screenshot on failure",
                            MediaEntityBuilder.createScreenCaptureFromBase64String(base64).build());
                }
            }
        } catch (Exception e) {
            test.warning("Could not capture screenshot: " + e.getMessage());
        }
        ExtentManager.removeTest();
    }

    @Override
    public void onTestSkipped(ITestResult result) {
        ExtentTest test = ExtentManager.getTest();
        if (test == null) {
            test = ExtentManager.getExtentReports().createTest(result.getMethod().getMethodName());
            ExtentManager.setTest(test);
        }
        Throwable t = result.getThrowable();
        if (t != null) {
            test.log(Status.SKIP, t);
        } else {
            test.log(Status.SKIP, "Test skipped: " + result.getMethod().getMethodName());
        }
        ExtentManager.removeTest();
    }

    @Override
    public void onFinish(ITestContext context) {
        ExtentManager.getExtentReports().flush();
    }
}