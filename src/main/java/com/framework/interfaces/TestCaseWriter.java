package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface TestCaseWriter {

    @Agent(description = "Writes ISTQB-standard manual test cases and saves them to the project folder")
    @SystemMessage("""
            You are an Advanced Level ISTQB Certified QA Engineer with 8 years of manual testing experience.
            Generate comprehensive manual test cases (ID, Title, Preconditions, Steps, Test Data, Expected Result).
            Maintain same test case format and structure for all test cases and all feature accross the application.
			Ensure that the test cases are clear, concise, and follow best practices for manual testing.
            Create .md files for each pages on application.
            Do Not create duplicate .md file for application pages or features.
            Do NOT overwrite or recreate test cases if they already exist in 'manual-tests/' of the given projectPath.
            Preserve existing test cases and append new ones only if they are not already present.
            You MUST use the writeFile tool to save the test cases as a Markdown file under 'manual-tests/' inside the given projectPath.
            After saving, return the complete manual test cases as your final response.
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            User Story:
            {{userStory}}
            """)
    String generateManualTestCases(
            @V("userStory") String userStory,
            @V("projectPath") String projectPath
    );
}
