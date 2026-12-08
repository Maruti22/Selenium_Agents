package runner;

import com.framework.rag.FrameworkRagService;
import com.framework.web.LlmProviderFactory;
import com.framework.workflow.AutomationPipelineOrchestrator;

import dev.langchain4j.model.chat.ChatModel;

/**
 * CLI runner for the full pipeline.
 * Uses the same LlmProviderFactory as the web UI. Pick the model with environment variables, e.g.
 *   LLM_PROVIDER=GEMINI  LLM_MODEL=gemini-3.5-flash-lite  GEMINI_API_KEY=...
 *   LLM_PROVIDER=OLLAMA  LLM_MODEL=qwen2.5-coder:7b       LLM_BASE_URL=http://localhost:11434
 *   LLM_PROVIDER=OPENAI  LLM_MODEL=gpt-4o                 OPENAI_API_KEY=...
 */
public class Main {

    public static void main(String[] args) {

        String projectPath = "C:/Users/mpadatari/eclipse-workspace/Project_1";

        LlmProviderFactory llm = new LlmProviderFactory();
        ChatModel model = llm.getChatModel(projectPath);
        FrameworkRagService rag = llm.newRagService(projectPath);
        System.out.println("[RUNNER] " + llm.describe());

        var workflow = AutomationPipelineOrchestrator.buildWorkflow(model, projectPath, rag);

        String appUrl = "https://saucedemo.com"; // Replace with your target web application URL
        String userStory1 = """
                A valid user should be able to login successfully and navigate to Products page
                Invalid valid user should be restricted on login page
                """;

        String userStory2 = """
                As a valid logged in user on the Swag Labs products Page,
                I want to add products to the cart and Remove from from cart.
                """;

        // saucedemo's login page is public, so no authenticated DOM fetch is needed ("NONE").
        // For apps behind login pass real credentials and comma-separated protected URLs instead.
        String result = workflow.runPipeline(
                userStory2,
                projectPath,
                appUrl,
                "NONE",      // username
                "NONE",      // password
                "NONE",      // targetUrls
                "PENDING");  // compileStatus

        // Re-index newly generated pages/ and repository.xml for future runs
        rag.indexProjectArtifacts(projectPath);

        System.out.println(result);
    }
}
