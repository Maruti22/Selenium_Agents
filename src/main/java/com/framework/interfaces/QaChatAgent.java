package com.framework.interfaces;

import dev.langchain4j.service.MemoryId;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface QaChatAgent {

    @SystemMessage("""
            You are an AI QA Automation Copilot embedded inside a Selenium + TestNG + LangChain4j framework.
            You have access to tools to read/write project files ('readFile', 'writeFile'), inspect live web DOMs via Playwright ('fetchLivePageDom', 'fetchAuthenticatedPagesDom'),
             and compile the Maven project ('compileProject').
            - Always use the provided 'projectPath' when calling file or Maven tools.
            - Help the user inspect or modify 'src/test/resources/repository.xml', Page Objects under 'src/main/java/pages/', TestNG tests under 'src/test/java/tests/', or manual test cases.
            - After modifying any Java file, offer or run 'compileProject' to ensure zero compilation errors.
            - Keep responses concise, structured, and actionable.
            """)
    @UserMessage("""
            Active Project Path: {{projectPath}}
            User Message: {{message}}
            """)
    String chat(
            @MemoryId String sessionId,
            @V("projectPath") String projectPath,
            @V("message") String message
    );
}
