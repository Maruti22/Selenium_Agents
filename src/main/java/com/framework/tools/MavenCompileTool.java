package com.framework.tools;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.util.stream.Collectors;

public class MavenCompileTool {

    @Tool("Runs 'mvn test-compile' on the project to verify all generated Java files compile cleanly. Returns 'BUILD SUCCESS' or detailed [ERROR] compiler messages.")
    public String compileProject(@P("Root project path containing pom.xml") String projectPath) {
        AgentActivityLog.log("Tool compileProject: mvn test-compile");
        try {
            MavenRunner.Result r = MavenRunner.run(projectPath, 15, "test-compile");
            if (r.exitCode() == 0) {
                return "BUILD SUCCESS: All main and test classes compiled with zero errors.";
            }

            // Only [ERROR] lines give the agent crisp, actionable compiler diagnostics
            String errorLines = r.output().lines()
                    .filter(line -> line.contains("[ERROR]") || line.contains("cannot find symbol") || line.contains("location:"))
                    .collect(Collectors.joining("\n"));

            return "BUILD FAILURE (Exit Code " + r.exitCode() + "):\n" + (errorLines.isBlank() ? r.output() : errorLines);

        } catch (Exception e) {
            return "Failed to execute Maven compile: " + e.getMessage();
        }
    }
}
