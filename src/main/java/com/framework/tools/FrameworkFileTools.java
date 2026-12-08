package com.framework.tools;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class FrameworkFileTools {

    @Tool("Reads the content of a file at the given path")
    public String readFile(@P("Full file path to read") String filePath) {
        AgentActivityLog.log("Tool readFile: " + filePath);
        try {
            return Files.readString(Paths.get(filePath));
        } catch (IOException e) {
            return "Error reading file: " + e.getMessage();
        }
    }

    @Tool("Writes a file inside the project. Changes to existing files (and new files, if the user enabled review) are shown to the user, who can approve, edit or reject them")
    public String writeFile(
            @P("Root project path") String projectPath,
            @P("Relative subfolder and filename") String relativeFilePath,
            @P("Complete file content to write") String content) {
        try {
            String cleanedContent = content
                    .replaceAll("^```[a-zA-Z]*\\s*\\n", "")
                    .replaceAll("\\n```\\s*$", "")
                    .trim();

            AgentActivityLog.log("Tool writeFile: " + relativeFilePath + " (" + cleanedContent.length() + " chars)");

            // Never let a model wipe a file with empty output (common with small local models)
            if (cleanedContent.isBlank()) {
                AgentActivityLog.log("Blocked empty write to " + relativeFilePath);
                return "ERROR: content for '" + relativeFilePath + "' was empty. Nothing was written. "
                        + "Call writeFile again with the COMPLETE file content.";
            }
            String xmlError = isXml(relativeFilePath) ? xmlProblem(cleanedContent) : null;
            if (xmlError != null) {
                AgentActivityLog.log("Blocked malformed XML for " + relativeFilePath + ": " + xmlError);
                return "ERROR: '" + relativeFilePath + "' is not well-formed XML (" + xmlError + "). Nothing was written. "
                        + "Fix the XML and call writeFile again with the complete document.";
            }

            Path targetPath = relativeFilePath.contains(":") || relativeFilePath.startsWith("/")
                    ? Paths.get(relativeFilePath)              // model passed an absolute path
                    : Paths.get(projectPath, relativeFilePath);

            boolean exists = Files.exists(targetPath);
            String existingContent = exists ? Files.readString(targetPath) : "";
            boolean newFile = !exists || existingContent.isBlank();

            String finalContent = cleanedContent;
            boolean userEdited = false;

            // Review: always for changes to existing files; for new files when "review new files" is on
            boolean unchanged = existingContent.strip().equals(cleanedContent.strip());
            boolean needsReview = !unchanged && (!newFile || FileApprovalManager.isReviewNewFiles());
            if (needsReview) {
                FileApprovalManager.Decision d = FileApprovalManager.requestApproval(
                        projectPath, relativeFilePath, existingContent, cleanedContent, newFile);
                if (!d.approved()) {
                    return "USER REJECTED the " + (newFile ? "creation of '" : "modification to '") + relativeFilePath
                            + "'. Do NOT retry writing this file; keep the existing version and proceed.";
                }
                finalContent = d.content();
                userEdited = d.edited();
            }

            if (targetPath.getParent() != null) {
                Files.createDirectories(targetPath.getParent());
            }
            Files.writeString(targetPath, finalContent);
            AgentActivityLog.log("Saved " + targetPath.toAbsolutePath() + (userEdited ? " (with your edits)" : ""));

            if (userEdited) {
                // Tell the model exactly what was saved so later steps build on the user's version
                return "Successfully wrote file to: " + targetPath.toAbsolutePath()
                        + "\nNOTE: the USER EDITED your proposal before approving. Treat the following as the current content "
                        + "of the file and keep the user's changes in any later step:\n" + finalContent;
            }
            return "Successfully wrote file to: " + targetPath.toAbsolutePath();

        } catch (Exception e) {
            AgentActivityLog.log("writeFile failed for " + relativeFilePath + ": " + e.getMessage());
            return "Error writing file: " + e.getMessage();
        }
    }

    public static boolean isXml(String path) {
        return path != null && path.toLowerCase().endsWith(".xml");
    }

    /** Null when the XML is well-formed, otherwise the parser message. */
    public static String xmlProblem(String xml) {
        try {
            javax.xml.parsers.DocumentBuilderFactory f = javax.xml.parsers.DocumentBuilderFactory.newInstance();
            javax.xml.parsers.DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(null);
            b.parse(new org.xml.sax.InputSource(new java.io.StringReader(xml)));
            return null;
        } catch (Exception e) {
            return e.getMessage();
        }
    }
}
