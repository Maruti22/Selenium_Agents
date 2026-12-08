package base;

import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.edge.EdgeDriver;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Optional;
import org.testng.annotations.Parameters;

import java.time.Duration;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Base class for every generated TestNG test.
 * Handles WebDriver lifecycle; the Extent listener is registered once in testng.xml.
 * Run with -Dbrowser=chrome|edge|firefox and -Dheadless=true|false.
 */
public class BaseTest {

    static {
        Logger.getLogger("org.openqa.selenium.devtools.CdpVersionFinder").setLevel(Level.WARNING);
    }

    private static final ThreadLocal<WebDriver> DRIVER = new ThreadLocal<>();

    public WebDriver getDriver() {
        return DRIVER.get();
    }

    @BeforeMethod(alwaysRun = true)
    @Parameters({"browser", "headless"})
    public void setUp(@Optional("chrome") String browser, @Optional("false") String headless) {
        boolean isHeadless = Boolean.parseBoolean(System.getProperty("headless", headless));
        String target = System.getProperty("browser", browser).toLowerCase();

        WebDriver driver = switch (target) {
            case "firefox" -> new FirefoxDriver();
            case "edge" -> new EdgeDriver();
            default -> {
                ChromeOptions options = new ChromeOptions();
                if (isHeadless) {
                    options.addArguments("--headless=new");
                }
                options.addArguments("--start-maximized");
                yield new ChromeDriver(options);
            }
        };

        // Explicit waits live in utils.LocatorReader; keep implicit wait at 0 so fallbacks stay fast
        driver.manage().timeouts().implicitlyWait(Duration.ZERO);
        driver.manage().timeouts().pageLoadTimeout(Duration.ofSeconds(30));
        DRIVER.set(driver);
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        WebDriver driver = DRIVER.get();
        if (driver != null) {
            driver.quit();
            DRIVER.remove();
        }
    }
}
