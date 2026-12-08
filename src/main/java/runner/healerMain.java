package runner;

import com.framework.web.LlmProviderFactory;
import com.framework.workflow.AutomationPipelineOrchestrator;

/**
 * CLI runner for the locator self-healer. Uses the same LLM settings as Main / the web UI
 * (LLM_PROVIDER, LLM_MODEL, LLM_API_KEY or GEMINI_API_KEY / OPENAI_API_KEY, LLM_BASE_URL).
 */
public class healerMain {

    public static void main(String[] args) {

        String projectPath = "C:/Users/mpadatari/eclipse-workspace/Project_1";
        String pageName = "LoginPage";              // page tag inside repository.xml
        String appUrl = "https://saucedemo.com";    // live page to compare against

        LlmProviderFactory llm = new LlmProviderFactory();
        System.out.println("[HEALER] " + llm.describe());

        var healerAgent = AutomationPipelineOrchestrator.buildHealerAgent(llm.getChatModel(projectPath));

        String healerResponse = healerAgent.healRepositoryLocators(projectPath, pageName, appUrl);

        System.out.println(healerResponse);
    }
}
