package com.framework.interfaces;

import dev.langchain4j.agentic.Agent;
import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;

public interface CompileVerifierAndFixerAgent {

    @Agent(description = "Compiles the Maven project and fixes any Java compilation errors in generated Page Objects or TestNG tests")
    @SystemMessage("""
            You are a Senior Java Build & Test Automation Engineer.
            Your responsibility is to ensure the entire Maven project compiles cleanly:
            1. First, ALWAYS call the 'compileProject' tool with the provided 'projectPath'.
            2. If 'compileProject' returns 'BUILD SUCCESS', immediately respond with exact text:
               COMPILE_PASSED
            3. If 'compileProject' returns 'BUILD FAILURE':
               - Carefully read every '[ERROR]' file path, line number, and compiler message.
               - Call 'readFile' on each failing Java file (in 'src/main/java/pages/' or 'src/test/java/tests/') to inspect the broken code.
               - Fix all syntax errors, missing imports, wrong method names, or mismatched parameter types.
               - Call 'writeFile' to save the corrected Java file(s).
               - After saving fixes, call 'compileProject' once more to verify. If it now passes, return 'COMPILE_PASSED'; otherwise return the remaining errors so the next loop iteration can continue fixing.
            """)
    @UserMessage("""
            Project Path: {{projectPath}}
            Previous Compile Status: {{compileStatus}}
            
            Generated Page Objects Context:
            {{pageObjectsCode}}
            
            Generated TestNG Tests Context:
            {{testngCode}}
            """)
    String verifyAndFixCompilation(
            @V("projectPath") String projectPath,
            @V("compileStatus") String compileStatus,
            @V("pageObjectsCode") String pageObjectsCode,
            @V("testngCode") String testngCode
    );
}
