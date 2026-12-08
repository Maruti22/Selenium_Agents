package reporting;

import com.aventstack.extentreports.ExtentReports;
import com.aventstack.extentreports.ExtentTest;
import com.aventstack.extentreports.reporter.ExtentSparkReporter;
import com.aventstack.extentreports.reporter.configuration.Theme;

public final class ExtentManager {

    public static final String REPORT_PATH = "target/extent-reports/ExtentReport.html";

    private static ExtentReports extentReports;
    private static final ThreadLocal<ExtentTest> TEST = new ThreadLocal<>();

    private ExtentManager() {
    }

    public static synchronized ExtentReports getExtentReports() {
        if (extentReports == null) {
            ExtentSparkReporter spark = new ExtentSparkReporter(REPORT_PATH);
            spark.config().setReportName("Automation Test Execution Report");
            spark.config().setDocumentTitle("Test Automation Report");
            spark.config().setTheme(Theme.STANDARD);
            spark.config().setEncoding("UTF-8");

            extentReports = new ExtentReports();
            extentReports.attachReporter(spark);
            extentReports.setSystemInfo("OS", System.getProperty("os.name") + " " + System.getProperty("os.version"));
            extentReports.setSystemInfo("Java Version", System.getProperty("java.version"));
            extentReports.setSystemInfo("Framework", "TestNG + Selenium WebDriver");
        }
        return extentReports;
    }

    public static ExtentTest getTest() {
        return TEST.get();
    }

    public static void setTest(ExtentTest test) {
        TEST.set(test);
    }

    public static void removeTest() {
        TEST.remove();
    }
}