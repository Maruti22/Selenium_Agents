package com.framework.workflow;

import com.framework.interfaces.*;
import com.framework.rag.FrameworkRagService;
import com.framework.tools.FrameworkFileTools;
import com.framework.tools.MavenCompileTool;
import com.framework.tools.PlaywrightDomTool;
import dev.langchain4j.agentic.Agent;
import dev.langchain4j.agentic.AgenticServices;
import dev.langchain4j.agentic.UntypedAgent;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.V;

/**
 * Wires every agent to the SAME ChatModel and the SAME RAG service.
 * Both come from LlmProviderFactory, so the model picked in the UI is used end to end.
 */
public class AutomationPipelineOrchestrator {

    public interface AutomationFrameworkWorkflow {
        @Agent
        String runPipeline(
                @V("userStory") String userStory,
                @V("projectPath") String projectPath,
                @V("appUrl") String appUrl,
                @V("username") String username,
                @V("password") String password,
                @V("targetUrls") String targetUrls,
                @V("compileStatus") String compileStatus
        );
    }

    public static LocatorHealerAgent buildHealerAgent(ChatModel chatModel) {
        return AiServices.builder(LocatorHealerAgent.class)
                .chatModel(chatModel)
                .tools(new FrameworkFileTools(), new PlaywrightDomTool())
                .build();
    }

    /**
     * @param chatModel  the active model from LlmProviderFactory#getChatModel
     * @param projectPath project root
     * @param ragService  from LlmProviderFactory#newRagService (embeddings from the same provider, or disabled)
     */
    public static AutomationFrameworkWorkflow buildWorkflow(ChatModel chatModel, String projectPath, FrameworkRagService ragService) {

        FrameworkFileTools fileTools = new FrameworkFileTools();
        PlaywrightDomTool playwrightDomTool = new PlaywrightDomTool();
        MavenCompileTool mavenCompileTool = new MavenCompileTool();

        // 1. Index existing pages/, utils/, repository.xml with the active provider's embedding model
        ragService.indexProjectArtifacts(projectPath);
        ContentRetriever frameworkRetriever = ragService.createContentRetriever();

        // 2. Manual Test Case Writer
        TestCaseWriter testCaseWriter = AgenticServices.agentBuilder(TestCaseWriter.class)
                .chatModel(chatModel)
                .tools(fileTools)
                .outputKey("manualTestCases")
                .build();

        // 3. Locator Finder -> retrieves existing XML tags to avoid duplicate locators
        LocatorFinder locatorFinder = AgenticServices.agentBuilder(LocatorFinder.class)
                .chatModel(chatModel)
                .tools(fileTools, playwrightDomTool)
                .contentRetriever(frameworkRetriever)
                .outputKey("locatorsRepo")
                .build();

        // 4. Page Object Generator -> retrieves existing POMs & LocatorReader methods to reuse them
        PageObjectGenerator pageObjectGenerator = AgenticServices.agentBuilder(PageObjectGenerator.class)
                .chatModel(chatModel)
                .tools(fileTools)
                .contentRetriever(frameworkRetriever)
                .outputKey("pageObjectsCode")
                .build();

        // 5. TestNG Generator -> retrieves existing Page Object methods to call them cleanly
        TestNgGenerator testNgGenerator = AgenticServices.agentBuilder(TestNgGenerator.class)
                .chatModel(chatModel)
                .tools(fileTools)
                .contentRetriever(frameworkRetriever)
                .outputKey("testngCode")
                .build();

        // 6. Self-Healing Compile Loop (Runs up to 3 times until 'COMPILE_PASSED')
        CompileVerifierAndFixerAgent compileFixer = AgenticServices.agentBuilder(CompileVerifierAndFixerAgent.class)
                .chatModel(chatModel)
                .tools(fileTools, mavenCompileTool)
                .contentRetriever(frameworkRetriever)
                .outputKey("compileStatus")
                .build();

        UntypedAgent selfHealingCompileLoop = AgenticServices.loopBuilder()
                .subAgents(compileFixer)
                .maxIterations(3)
                .exitCondition(scope -> {
                    Object status = scope.readState("compileStatus");
                    return status != null && status.toString().contains("COMPILE_PASSED");
                })
                .outputKey("compileStatus")
                .build();

        // 7. Extent Report Agent
        ExtentReportAgent extentReportAgent = AgenticServices.agentBuilder(ExtentReportAgent.class)
                .chatModel(chatModel)
                .tools(fileTools)
                .outputKey("extentReportSummary")
                .build();

        // Chain the full pipeline including the embedded self-healing loop
        return AgenticServices.sequenceBuilder(AutomationFrameworkWorkflow.class)
                .subAgents(
                        testCaseWriter,
                        locatorFinder,
                        pageObjectGenerator,
                        testNgGenerator,
                        selfHealingCompileLoop,
                        extentReportAgent
                )
                .outputKey("extentReportSummary")
                .build();
    }
}
