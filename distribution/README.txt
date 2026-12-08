QA Agentic Studio - standalone
==============================

WHAT YOU GET
  qa-agentic-studio.jar            the application
  Start-QA-Agentic-Studio.cmd      double-click to start (Windows)

REQUIREMENTS ON EACH MACHINE
  1. JDK 17 or newer (a JDK, not just a JRE - generated tests are compiled with it).
     Check in cmd:  java -version   and   javac -version
  2. Google Chrome (or Edge / Firefox) for running the Selenium tests.
  3. Internet access on first use: Maven (if not installed), Maven dependencies
     and the Playwright browser (~150 MB) are downloaded once.
  4. One LLM option:
       - Gemini or OpenAI API key, or
       - Ollama running locally (ollama pull qwen3:8b  and  ollama pull nomic-embed-text), or
       - Claude Code CLI installed and signed in (run "claude" once in cmd) - no API key needed.

START
  Double-click Start-QA-Agentic-Studio.cmd  (or: java -jar qa-agentic-studio.jar)
  The browser opens at http://localhost:8080. Keep the black window open while you work.

FIRST TIME
  1. "0. Projects"     -> Create a new test project (name + folder) or open an existing one.
  2. "1. LLM Settings" -> pick provider, "Load available models", "Save & Activate Model".
  3. "2. Generator Studio" -> application URL + user story -> Run pipeline.
  4. "5. Test Runner"  -> run the tests and view the Extent report.

TIPS
  - RAG works with every provider: "RAG embeddings: Built-in (local)" needs no API key or extra calls.
  - Tick "Review & edit new files" in Generator Studio to check every generated file before it is saved;
    in the review dialog you can edit the proposed code, then "Save my edited version".
  - Every test run is kept in <project>\reports\ (Report history: View / Download).

WHERE THINGS ARE STORED (per Windows user)
  %USERPROFILE%\.qa-agentic-studio\settings.json   active/recent projects, LLM choice, API keys
  %USERPROFILE%\.qa-agentic-studio\maven\          Maven, if it had to be downloaded
  Your test projects stay in the folders you chose.

The app only listens on this computer (127.0.0.1). It is not reachable from other machines.

OPTIONAL ENVIRONMENT VARIABLES
  QA_STUDIO_PORT          port (default 8080)
  QA_STUDIO_NO_BROWSER    true = don't open the browser
  QA_STUDIO_HOME          different settings folder
  GEMINI_API_KEY / OPENAI_API_KEY
  OLLAMA_NUM_CTX, OLLAMA_EMBEDDING_MODEL
  CLAUDE_CODE_CLI, CLAUDE_CODE_TIMEOUT_MINUTES
  MAVEN_HOME              use a specific Maven installation
