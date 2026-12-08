package utils;

import org.openqa.selenium.By;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class LocatorReader {

    private static final String REPOSITORY_FILE = "repository.xml";
    private static final List<String> PRIORITY_ORDER = List.of(
            "id", "name", "cssSelector", "xpath", "className", "linkText", "partialLinkText", "tagName"
    );

    private static Document xmlDocument;

    static {
        loadXml();
    }

    private static void loadXml() {
        try (InputStream is = LocatorReader.class.getClassLoader().getResourceAsStream(REPOSITORY_FILE)) {
            if (is == null) {
                throw new RuntimeException("Could not find '" + REPOSITORY_FILE + "' in src/test/resources/");
            }
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            DocumentBuilder builder = factory.newDocumentBuilder();
            xmlDocument = builder.parse(is);
            xmlDocument.getDocumentElement().normalize();
        } catch (Exception e) {
            throw new RuntimeException("Failed to load " + REPOSITORY_FILE + ": " + e.getMessage(), e);
        }
    }

    public static By getLocator(String pageName, String elementName) {
        List<By> locators = getAllLocators(pageName, elementName);
        if (locators.isEmpty()) {
            throw new IllegalArgumentException(
                    "No locators found in repository.xml for Page: '" + pageName + "', Element: '" + elementName + "'"
            );
        }
        return locators.get(0);
    }

    public static List<By> getAllLocators(String pageName, String elementName) {
        NodeList pageNodes = xmlDocument.getElementsByTagName(pageName);
        if (pageNodes.getLength() == 0) {
            throw new IllegalArgumentException("Page '" + pageName + "' not found in " + REPOSITORY_FILE);
        }

        Element pageElement = (Element) pageNodes.item(0);
        NodeList elementNodes = pageElement.getElementsByTagName(elementName);
        if (elementNodes.getLength() == 0) {
            throw new IllegalArgumentException(
                    "Element '" + elementName + "' not found under Page '" + pageName + "' in " + REPOSITORY_FILE
            );
        }

        Element targetElement = (Element) elementNodes.item(0);
        NodeList strategyNodes = targetElement.getChildNodes();

        Map<String, String> strategies = new LinkedHashMap<>();
        for (int i = 0; i < strategyNodes.getLength(); i++) {
            Node node = strategyNodes.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE) {
                String strategyType = node.getNodeName().trim();
                String locatorValue = node.getTextContent().trim();
                if (!locatorValue.isEmpty()) {
                    strategies.put(strategyType, locatorValue);
                }
            }
        }

        List<By> byList = new ArrayList<>();
        for (String key : PRIORITY_ORDER) {
            if (strategies.containsKey(key)) {
                byList.add(toSeleniumBy(key, strategies.remove(key)));
            }
        }
        for (Map.Entry<String, String> entry : strategies.entrySet()) {
            byList.add(toSeleniumBy(entry.getKey(), entry.getValue()));
        }

        return byList;
    }

    /**
     * Waits for an element to become visible using multi-locator fallback from repository.xml.
     */
    public static WebElement waitForVisibleWithFallback(
            WebDriver driver, String pageName, String elementName, int timeoutSeconds) {
        List<By> locators = getAllLocators(pageName, elementName);
        WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(timeoutSeconds));
        RuntimeException lastException = null;

        for (By by : locators) {
            try {
                return wait.until(ExpectedConditions.visibilityOfElementLocated(by));
            } catch (TimeoutException | NoSuchElementException e) {
                lastException = e;
            }
        }
        throw lastException != null ? lastException : new NoSuchElementException(
                "Element not visible using any strategy in repository.xml: " + pageName + "." + elementName);
    }

    /**
     * Waits for an element to become clickable using multi-locator fallback from repository.xml.
     */
    public static WebElement waitForClickableWithFallback(
            WebDriver driver, String pageName, String elementName, int timeoutSeconds) {
        List<By> locators = getAllLocators(pageName, elementName);
        WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(timeoutSeconds));
        RuntimeException lastException = null;

        for (By by : locators) {
            try {
                return wait.until(ExpectedConditions.elementToBeClickable(by));
            } catch (TimeoutException | NoSuchElementException e) {
                lastException = e;
            }
        }
        throw lastException != null ? lastException : new NoSuchElementException(
                "Element not clickable using any strategy in repository.xml: " + pageName + "." + elementName);
    }

    private static By toSeleniumBy(String type, String value) {
        return switch (type) {
            case "id" -> By.id(value);
            case "name" -> By.name(value);
            case "cssSelector", "css" -> By.cssSelector(value);
            case "xpath" -> By.xpath(value);
            case "className" -> By.className(value);
            case "linkText" -> By.linkText(value);
            case "partialLinkText" -> By.partialLinkText(value);
            case "tagName" -> By.tagName(value);
            default -> throw new IllegalArgumentException("Unsupported locator type in XML: " + type);
        };
    }
}
