let sessionId = 'session-' + Math.random().toString(36).substring(2, 9);
let activeApproval = null;
const handledApprovals = new Set();   // ids already approved/rejected, never re-open them
let activitySeq = 0;
let activityTimer = null;

function getProjectPath() {
    return document.getElementById('globalProjectPath').value.trim();
}

function onProviderChange() {
    const p = document.getElementById('llmProvider').value;
    const modelInput = document.getElementById('llmModelName');
    const urlInput = document.getElementById('llmBaseUrl');

    if (p === 'GEMINI') {
        modelInput.value = 'gemini-3.5-flash-lite';
        urlInput.value = '';
    } else if (p === 'CLAUDE_CODE') {
        modelInput.value = 'sonnet';
        urlInput.value = ''; // Blank = uses local 'claude' CLI directly; or enter local proxy URL
    } else if (p === 'OLLAMA') {
        modelInput.value = 'qwen2.5-coder:7b';
        urlInput.value = 'http://localhost:11434';
    } else if (p === 'OPENAI') {
        modelInput.value = 'gpt-4o';
        urlInput.value = '';
    }
    document.getElementById('llmApiKey').value = '';
    updateRagHint();
    loadAvailableModels();
}

// Fetch the models the selected provider offers right now (Gemini / OpenAI / Ollama live, Claude Code aliases)
async function loadAvailableModels() {
    const statusEl = document.getElementById('llmModelsStatus');
    const list = document.getElementById('llmModelOptions');
    const btn = document.getElementById('loadModelsBtn');
    const cfg = getLiveLlmConfig();
    statusEl.style.color = '#64748b';
    statusEl.innerText = `Loading models from ${cfg.provider}...`;
    btn.disabled = true;
    try {
        const res = await fetch('/api/llm/models', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ provider: cfg.provider, apiKey: cfg.apiKey, baseUrl: cfg.baseUrl })
        });
        const data = await res.json();
        list.innerHTML = '';
        (data.models || []).forEach(m => {
            const opt = document.createElement('option');
            opt.value = m;
            list.appendChild(opt);
        });
        if (data.error) {
            statusEl.style.color = '#b91c1c';
            statusEl.innerText = `Could not load models: ${data.error}`;
        } else {
            statusEl.innerText = `${(data.models || []).length} model(s) available (${data.source}). Click the model box to pick one.`;
        }
    } catch (err) {
        statusEl.style.color = '#b91c1c';
        statusEl.innerText = 'Could not load models: ' + err.message;
    } finally {
        btn.disabled = false;
    }
}

async function saveLlmSettings() {
    const statusEl = document.getElementById('llmSaveStatus');
    statusEl.style.color = '#059669';
    statusEl.innerText = 'Saving configuration...';

    try {
        const res = await fetch('/api/llm/config', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ ...getLiveLlmConfig(), projectPath: getProjectPath() })
        });
        const data = await res.json();
        if (!res.ok || data.error) throw new Error(data.error || res.statusText);
        document.getElementById('llmApiKey').value = '';   // key now held by the server
        updateActiveLlmBadge(data.config);
        statusEl.innerText = `Active for all agents: ${data.config.provider} (${data.config.modelName})` +
            (data.config.ragActive ? ` | RAG on (${data.config.embeddingModel})`
                : !data.config.ragSupported ? ' | RAG not available for this provider' : ' | RAG off');
    } catch (err) {
        statusEl.style.color = '#b91c1c';
        statusEl.innerText = 'Not saved: ' + err.message;
    }
}

function updateActiveLlmBadge(cfg) {
    const badge = document.getElementById('activeLlmBadge');
    if (!badge || !cfg) return;
    badge.innerText = `LLM: ${cfg.provider} / ${cfg.modelName}` + (cfg.ragActive ? ' + RAG' : '') + (cfg.hasApiKey || cfg.provider === 'OLLAMA' || cfg.provider === 'CLAUDE_CODE' ? '' : ' (no key)');
}

// On page load, show the model the server is actually using
async function loadActiveLlmConfig() {
    try {
        const res = await fetch('/api/llm/config');
        const cfg = await res.json();
        document.getElementById('llmProvider').value = cfg.provider;
        document.getElementById('llmModelName').value = cfg.modelName;
        document.getElementById('llmBaseUrl').value = cfg.baseUrl || '';
        document.getElementById('llmTemperature').value = cfg.temperature;
        document.getElementById('llmRagEnabled').checked = cfg.ragEnabled !== false;
        document.getElementById('llmEmbeddingSource').value = cfg.embeddingSource || 'LOCAL';
        window.localEmbeddingError = cfg.localEmbeddingError || '';
        document.getElementById('llmClaudeReadAccess').checked = cfg.claudeReadAccess !== false;
        updateRagHint();
        updateActiveLlmBadge(cfg);
        loadAvailableModels();
    } catch (e) {}
}
document.addEventListener('DOMContentLoaded', loadActiveLlmConfig);

// Tab Switching
function switchTab(tabName) {
    ['projects', 'studio', 'chat', 'explorer', 'reports', 'settings'].forEach(t => {
        document.getElementById('tab-' + t).classList.add('hidden');
        document.getElementById('btn-tab-' + t).classList.remove('tab-active');
    });

    document.getElementById('tab-' + tabName).classList.remove('hidden');
    document.getElementById('btn-tab-' + tabName).classList.add('tab-active');

    if (tabName === 'projects') loadProjects();
    if (tabName === 'explorer') loadFileList();
    if (tabName === 'reports') { reloadReportIframe(); loadReportHistory(); loadTestCatalog(); }
}


// 1. Run Sequential Agentic Pipeline
const GENERATE_LABEL = 'Generate Manual Tests, Locators, Page Objects & TestNG Suite';
let pipelineRequestActive = false;
let statusTimer = null;

async function runPipeline() {
    if (pipelineRequestActive) return;
    const out = document.getElementById('pipelineOutput');
    pipelineRequestActive = true;
    setGenerateBusy(true, 'Starting agents...');
    renderStages({ running: true, current: 0, elapsedSeconds: 0, stages: STAGE_NAMES.map((name, i) => ({ n: i + 1, name, state: 'pending', seconds: 0 })) });
    out.innerText = 'Executing sequential agent workflow...\nIf an existing file is updated, an approval dialog will pop up automatically.\n\n--- Live agent activity ---\n';
    await startActivityFeed(out);
    startStatusPolling();

    try {
        const res = await fetch('/api/pipeline/run', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                projectPath: getProjectPath(),
                appUrl: document.getElementById('appUrl').value.trim(),
                username: document.getElementById('authUsername').value.trim(),
                password: document.getElementById('authPassword').value.trim(),
                targetUrls: document.getElementById('targetUrls').value.trim(),
                userStory: document.getElementById('userStory').value.trim(),
                llmConfig: getLiveLlmConfig()
            })
        });
        const data = await res.json();
        stopActivityFeed();
        out.innerText = (data.error
            ? 'ERROR: ' + data.error
            : 'STATUS: ' + data.status + '\nLLM: ' + data.llm + '\n\n' + data.summary)
            + '\n\n--- Agent activity ---\n' + (out.dataset.activity || '');
        loadActiveLlmConfig();
    } catch (err) {
        out.innerText += '\nError: ' + err.message;
    } finally {
        pipelineRequestActive = false;
        // One last status read so the stages show their final colours; keep polling if the server is still busy
        const st = await pollStatus();
        if (!st || !st.pipeline.running) {
            stopStatusPolling();
            stopActivityFeed();
            setGenerateBusy(false);
        }
    }
}

const STAGE_NAMES = [
    'Manual Test Case Writer', 'Playwright Locator Finder (XML)', 'Selenium Page Object Generator',
    'TestNG Case Generator', 'Self-Healing Compile Loop', 'Extent Report & RAG Indexing'];

function setGenerateBusy(busy, label) {
    const btn = document.getElementById('runPipelineBtn');
    btn.disabled = busy;
    btn.innerHTML = busy ? `<span class="spinner"></span>${escapeHtml(label || 'Agents working...')}` : GENERATE_LABEL;
    btn.title = busy ? 'Agents are working. The button is enabled again when the run finishes.' : '';
}

function fmtDuration(sec) {
    sec = Math.max(0, Math.round(sec || 0));
    return Math.floor(sec / 60) + ':' + String(sec % 60).padStart(2, '0');
}

function renderStages(p) {
    if (!p || !p.stages) return;
    p.stages.forEach(s => {
        const li = document.getElementById('step-' + s.n);
        if (!li) return;
        li.className = s.state;
        const label = s.state === 'running' ? `running ${fmtDuration(s.seconds)}`
            : s.state === 'done' ? (s.seconds ? `done ${fmtDuration(s.seconds)}` : 'done')
            : s.state === 'failed' ? 'failed' : '';
        li.innerHTML = `<span class="dot"></span> ${s.n}. ${escapeHtml(s.name)}<span class="stage-time">${label}</span>`;
    });
    const status = document.getElementById('stageStatus');
    const allDone = p.stages.every(s => s.state === 'done');
    if (p.running) {
        const cur = p.stages.find(s => s.n === p.current);
        status.style.color = '#92400e';
        status.innerText = cur
            ? `Step ${p.current}/${p.stages.length}: ${cur.name} - ${fmtDuration(p.elapsedSeconds)} elapsed`
            : `Preparing agents... ${fmtDuration(p.elapsedSeconds)} elapsed`;
    } else if (p.error) {
        status.style.color = '#b91c1c';
        status.innerText = `Stopped at step ${p.current || 1}: ${p.error}`;
    } else if (allDone) {
        status.style.color = '#047857';
        status.innerText = `All stages completed in ${fmtDuration(p.elapsedSeconds)}.`;
    } else {
        status.innerText = '';
    }
}

async function pollStatus() {
    try {
        const res = await fetch('/api/status?sessionId=' + encodeURIComponent(sessionId));
        const data = await res.json();
        renderStages(data.pipeline);
        if (data.pipeline.running) {
            const cur = data.pipeline.stages.find(s => s.n === data.pipeline.current);
            setGenerateBusy(true, cur ? `Agents working... Step ${cur.n}/6: ${cur.name}` : 'Agents working...');
        }
        return data;
    } catch (e) {
        return null;
    }
}

function startStatusPolling() {
    stopStatusPolling();
    statusTimer = setInterval(async () => {
        const st = await pollStatus();
        // Run finished while this page was not the one that started it (e.g. after a reload)
        if (st && !st.pipeline.running && !pipelineRequestActive) {
            stopStatusPolling();
            stopActivityFeed();
            setGenerateBusy(false);
        }
    }, 1500);
}

function stopStatusPolling() {
    if (statusTimer) clearInterval(statusTimer);
    statusTimer = null;
}

// After a page reload, pick up a run that is still going on the server
document.addEventListener('DOMContentLoaded', async () => {
    const st = await pollStatus();
    if (st && st.pipeline.running) {
        await startActivityFeed(document.getElementById('pipelineOutput'));
        startStatusPolling();
    }
});

// 2. Agent Chat Copilot
let chatBusy = false;
let chatActivityTimer = null;
const CHAT_PLACEHOLDER = 'Ask Copilot to edit repository.xml, add a test, or compile...';

function setChatBusy(busy) {
    chatBusy = busy;
    const input = document.getElementById('chatInput');
    const btn = document.getElementById('sendChatBtn');
    input.disabled = busy;
    btn.disabled = busy;
    btn.innerHTML = busy ? '<span class="spinner"></span>Working...' : 'Send';
    input.placeholder = busy ? 'Copilot is working on your message. You can send the next one when it replies.' : CHAT_PLACEHOLDER;
    if (!busy) input.focus();
}

/** Shows what the copilot is doing (LLM thinking, tool calls) until its reply arrives. */
async function startChatWorkingBubble() {
    const box = document.getElementById('chatMessages');
    const bubble = document.createElement('div');
    bubble.className = 'bubble bubble-agent working-bubble';
    bubble.innerHTML = '<div class="bubble-sender">QA Copilot</div><div class="head"><span class="spinner dark"></span>Thinking... 0:00</div><div class="lines"></div>';
    box.appendChild(bubble);
    box.scrollTop = box.scrollHeight;

    let seq = 0;
    try { seq = (await (await fetch('/api/activity?after=0')).json()).lastSeq; } catch (e) {}
    const started = Date.now();
    const lines = [];
    chatActivityTimer = setInterval(async () => {
        try {
            const data = await (await fetch('/api/activity?after=' + seq)).json();
            data.entries.forEach(e => { lines.push(e.message); seq = e.seq; });
        } catch (e) {}
        bubble.querySelector('.head').innerHTML = `<span class="spinner dark"></span>Working... ${fmtDuration((Date.now() - started) / 1000)}`;
        bubble.querySelector('.lines').innerText = lines.slice(-4).join('\n');
        box.scrollTop = box.scrollHeight;
    }, 1500);
    return bubble;
}

function stopChatWorkingBubble(bubble) {
    if (chatActivityTimer) clearInterval(chatActivityTimer);
    chatActivityTimer = null;
    if (bubble) bubble.remove();
}

async function sendChat() {
    if (chatBusy) return;                 // one message at a time
    const input = document.getElementById('chatInput');
    const msg = input.value.trim();
    if (!msg) return;

    appendChatBubble('You', msg, true);
    input.value = '';
    setChatBusy(true);
    const working = await startChatWorkingBubble();

    try {
        const res = await fetch('/api/chat', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                sessionId,
                projectPath: getProjectPath(),
                message: msg,
                llmConfig: getLiveLlmConfig()
            })
        });
        const data = await res.json();
        stopChatWorkingBubble(working);
        if (data.error) {
            appendChatBubble('System Error', data.error, false);
        } else {
            appendChatBubble('QA Copilot', data.reply, false);
            loadActiveLlmConfig();
        }
    } catch (err) {
        stopChatWorkingBubble(working);
        appendChatBubble('System Error', err.message, false);
    } finally {
        stopChatWorkingBubble(working);
        setChatBusy(false);
    }
}

function appendChatBubble(sender, text, isUser) {
    const box = document.getElementById('chatMessages');
    const wrapper = document.createElement('div');
    wrapper.className = 'bubble ' + (isUser ? 'bubble-user' : (sender === 'System Error' ? 'bubble-error' : 'bubble-agent'));
    wrapper.innerHTML = `<div class="bubble-sender">${escapeHtml(sender)}</div><pre class="bubble-text">${escapeHtml(text)}</pre>`;
    box.appendChild(wrapper);
    box.scrollTop = box.scrollHeight;
}

function clearChat() {
    if (chatBusy) return;   // don't start a new session while the copilot is still answering
    sessionId = 'session-' + Math.random().toString(36).substring(2, 9);
    document.getElementById('chatMessages').innerHTML = '';
}

// 3. Repository & Code Explorer + Self-Healer
async function loadFileList() {
    const res = await fetch('/api/files?projectPath=' + encodeURIComponent(getProjectPath()));
    const files = await res.json();
    const ul = document.getElementById('fileList');
    ul.innerHTML = '';
    if (!Array.isArray(files)) {
        ul.innerHTML = `<li style="color:#b91c1c;">${escapeHtml(files.error || 'No project selected.')}</li>`;
        return;
    }
    files.forEach(f => {
        const li = document.createElement('li');
        li.className = 'px-2 py-1.5 rounded hover:bg-indigo-50 cursor-pointer text-slate-700 truncate';
        li.innerText = f;
        li.onclick = () => viewFileContent(f);
        ul.appendChild(li);
    });
}

async function viewFileContent(relativePath) {
    document.getElementById('selectedFileName').innerText = relativePath;
    const res = await fetch(`/api/files/content?projectPath=${encodeURIComponent(getProjectPath())}&relativePath=${encodeURIComponent(relativePath)}`);
    const data = await res.json();
    document.getElementById('fileContentViewer').innerText = data.content;
}

async function triggerHeal() {
    const btn = document.getElementById('healBtn');
    btn.disabled = true;
    btn.innerText = 'Healing DOM...';
    try {
        const res = await fetch('/api/pipeline/heal', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
			body: JSON.stringify({
			    projectPath: getProjectPath(),
			    pageName: document.getElementById('healPageName').value.trim(),
			    appUrl: document.getElementById('healPageUrl').value.trim(),
			    llmConfig: getLiveLlmConfig()
			})

        });
        const data = await res.json();
        document.getElementById('selectedFileName').innerText = 'Healing Report';
        document.getElementById('fileContentViewer').innerText = data.error ? 'ERROR: ' + data.error : ('LLM: ' + data.llm + '\n\n' + data.report);
        loadFileList();
    } finally {
        btn.disabled = false;
        btn.innerText = 'Heal Page Locators';
    }
}

// 4. TestNG Runner & Extent Report
// ---------------------------------------------------------------- Test Runner: tags & selection
let testCatalog = { tests: [], tags: [], untagged: 0 };
const selectedTags = new Set();
const selectedTests = new Set();

async function loadTestCatalog() {
    try {
        const res = await fetch('/api/tests/catalog?projectPath=' + encodeURIComponent(getProjectPath()));
        const data = await res.json();
        if (data.error) throw new Error(data.error);
        testCatalog = data;
        // drop selections that no longer exist
        [...selectedTags].forEach(t => { if (!data.tags.some(x => x.tag === t)) selectedTags.delete(t); });
        [...selectedTests].forEach(id => { if (!data.tests.some(x => x.id === id)) selectedTests.delete(id); });
    } catch (e) {
        testCatalog = { tests: [], tags: [], untagged: 0, error: e.message };
    }
    renderTagChips();
    renderTestList();
    updateSelectionSummary();
}

function renderTagChips() {
    const box = document.getElementById('tagChips');
    box.innerHTML = '';
    if (testCatalog.error) {
        box.innerHTML = `<span style="color:#b91c1c; font-size:12px;">${escapeHtml(testCatalog.error)}</span>`;
    } else if (!testCatalog.tags.length) {
        box.innerHTML = '<span style="color:#64748b; font-size:12px;">No tags found yet. New tests are tagged automatically; use "Auto-tag" for existing ones.</span>';
    }
    testCatalog.tags.forEach(t => {
        const chip = document.createElement('span');
        chip.className = 'tag-chip' + (selectedTags.has(t.tag) ? ' selected' : '');
        chip.innerHTML = `${escapeHtml(t.tag)}<span class="count">${t.count}</span>`;
        chip.onclick = () => {
            selectedTags.has(t.tag) ? selectedTags.delete(t.tag) : selectedTags.add(t.tag);
            renderTagChips();
            updateSelectionSummary();
        };
        box.appendChild(chip);
    });
    const autoBtn = document.getElementById('autoTagBtn');
    autoBtn.classList.toggle('hidden', !testCatalog.untagged);
    autoBtn.innerText = `Auto-tag ${testCatalog.untagged} untagged test(s)`;
}

function renderTestList() {
    const box = document.getElementById('testList');
    const q = (document.getElementById('testFilter').value || '').toLowerCase();
    box.innerHTML = '';
    let currentClass = null;
    testCatalog.tests
        .filter(t => !q || (t.method + ' ' + t.description + ' ' + t.tags.join(' ') + ' ' + t.className).toLowerCase().includes(q))
        .forEach(t => {
            if (t.className !== currentClass) {
                currentClass = t.className;
                const h = document.createElement('div');
                h.className = 'cls';
                h.innerText = t.className;
                box.appendChild(h);
            }
            const label = document.createElement('label');
            if (!t.enabled) label.className = 'disabled';
            label.innerHTML = `<input type="checkbox" ${selectedTests.has(t.id) ? 'checked' : ''} ${t.enabled ? '' : 'disabled'}>
                <span><b>${escapeHtml(t.method)}</b>${t.enabled ? '' : ' (disabled)'}
                <span class="tags">${t.tags.length ? '[' + t.tags.map(escapeHtml).join(', ') + ']' : '[no tags]'}</span><br>
                <span class="desc">${escapeHtml(t.description || '')}</span></span>`;
            label.querySelector('input').onchange = (e) => {
                e.target.checked ? selectedTests.add(t.id) : selectedTests.delete(t.id);
                updateSelectionSummary();
            };
            box.appendChild(label);
        });
    if (!box.children.length) box.innerHTML = '<span style="color:#64748b;">No tests found.</span>';
}

/** Tests that a selective run will execute: any selected tag OR picked individually. */
function resolveSelection() {
    const tagsLower = new Set([...selectedTags].map(t => t.toLowerCase()));
    return testCatalog.tests.filter(t => t.enabled &&
        (selectedTests.has(t.id) || t.tags.some(x => tagsLower.has(x.toLowerCase()))));
}

function updateSelectionSummary() {
    const n = resolveSelection().length;
    const btn = document.getElementById('runSelectedBtn');
    btn.disabled = n === 0;
    btn.innerText = `Run selected (${n})`;
    const parts = [];
    if (selectedTags.size) parts.push('tags: ' + [...selectedTags].join(', '));
    if (selectedTests.size) parts.push(selectedTests.size + ' picked test(s)');
    document.getElementById('selectionSummary').innerText = parts.length
        ? `${n} test(s) will run (${parts.join(' + ')}).`
        : `${testCatalog.tests.length} test(s) in project. Select tags or tests, or use "Run all tests".`;
}

function clearSelection() {
    selectedTags.clear();
    selectedTests.clear();
    renderTagChips();
    renderTestList();
    updateSelectionSummary();
}

async function autoTagTests() {
    const btn = document.getElementById('autoTagBtn');
    btn.disabled = true;
    try {
        const res = await fetch('/api/tests/auto-tag', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ projectPath: getProjectPath() })
        });
        const data = await res.json();
        if (data.error) throw new Error(data.error);
        document.getElementById('selectionSummary').innerText =
            `Tagged ${data.tagged} test method(s) in ${Object.keys(data.files).length} file(s). You can edit the tags in the test classes.`;
        await loadTestCatalog();
    } catch (e) {
        document.getElementById('selectionSummary').innerText = 'Auto-tag failed: ' + e.message;
    } finally {
        btn.disabled = false;
    }
}

async function runTestNgSuite(selectedOnly) {
    const allBtn = document.getElementById('runTestsBtn');
    const selBtn = document.getElementById('runSelectedBtn');
    const consoleBox = document.getElementById('testConsoleBox');
    const payload = { projectPath: getProjectPath() };
    if (selectedOnly) {
        payload.tags = [...selectedTags];
        payload.tests = [...selectedTests];
    }
    allBtn.disabled = true;
    selBtn.disabled = true;
    consoleBox.classList.remove('hidden');
    consoleBox.innerText = selectedOnly
        ? `Running ${resolveSelection().length} selected test(s)...`
        : 'Running all tests (testng.xml)...';

    try {
        const res = await fetch('/api/tests/run', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });
        const data = await res.json();
        consoleBox.innerText = data.error ? 'ERROR: ' + data.error : data.output;
        const r = data.report;
        document.getElementById('lastRunSummary').innerText = r
            ? `Last run ${r.date} ${r.time} (${r.selection}): ${r.passed ?? '?'} passed, ${r.failed ?? '?'} failed, ${r.skipped ?? '?'} skipped - saved as reports/${r.name}`
            : (data.error ? '' : 'The run produced no Extent report.');
        reloadReportIframe();
        loadReportHistory();
    } catch (err) {
        consoleBox.innerText = 'Error: ' + err.message;
    } finally {
        allBtn.disabled = false;
        updateSelectionSummary();
    }
}

async function openReportsFolder() {
    await fetch('/api/reports/open-folder', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ projectPath: getProjectPath() })
    });
}

function reloadReportIframe(name) {
    document.getElementById('extentReportFrame').src = '/api/report?projectPath=' + encodeURIComponent(getProjectPath())
        + (name ? '&name=' + encodeURIComponent(name) : '') + '&t=' + Date.now();
}

// ---------------------------------------------------------------- Extent report history / download
function downloadReport(name) {
    window.location.href = '/api/reports/download?projectPath=' + encodeURIComponent(getProjectPath())
        + (name ? '&name=' + encodeURIComponent(name) : '');
}

let reportHistoryData = [];

async function loadReportHistory() {
    try {
        const res = await fetch('/api/reports?projectPath=' + encodeURIComponent(getProjectPath()));
        const data = await res.json();
        reportHistoryData = data.error ? [] : (data.history || []);
        reportHistoryData.error = data.error;
    } catch (e) {
        reportHistoryData = [];
    }
    // date filter: All + each run date (newest first)
    const sel = document.getElementById('reportDateFilter');
    const keep = sel.value;
    const dates = [...new Set(reportHistoryData.map(h => h.date))];
    sel.innerHTML = '<option value="">All dates</option>' + dates.map(d => `<option value="${escapeHtml(d)}">${escapeHtml(d)}</option>`).join('');
    if (dates.includes(keep)) sel.value = keep;
    renderReportHistory();
}

function renderReportHistory() {
    const body = document.getElementById('reportHistory');
    const date = document.getElementById('reportDateFilter').value;
    const rows = reportHistoryData.filter(h => !date || h.date === date);
    body.innerHTML = '';
    if (!rows.length) {
        body.innerHTML = `<tr><td colspan="8" style="color:#64748b;">${escapeHtml(reportHistoryData.error || 'No saved runs yet. Run tests to create one.')}</td></tr>`;
        return;
    }
    let lastDate = null;
    rows.forEach(h => {
        const ok = h.exitCode === 0;
        const tr = document.createElement('tr');
        tr.innerHTML = `<td style="font-weight:${h.date !== lastDate ? 700 : 400}; color:${h.date !== lastDate ? '#0f172a' : '#94a3b8'};">${escapeHtml(h.date)}</td>
            <td>${escapeHtml(h.time)}</td>
            <td style="max-width:280px; color:#475569;">${escapeHtml(h.selection || 'All tests')}</td>
            <td style="font-weight:600; color:${ok ? '#059669' : '#b91c1c'};">${ok ? 'PASSED' : 'FAILED'}</td>
            <td>${h.passed ?? '-'}</td><td>${h.failed ?? '-'}</td><td>${h.skipped ?? '-'}</td>
            <td style="text-align:right; white-space:nowrap;">
                <a href="#" data-view="1">View</a> &nbsp;|&nbsp; <a href="#" data-dl="1">Download</a>
            </td>`;
        tr.querySelector('[data-view]').onclick = (e) => { e.preventDefault(); reloadReportIframe(h.name); };
        tr.querySelector('[data-dl]').onclick = (e) => { e.preventDefault(); downloadReport(h.name); };
        body.appendChild(tr);
        lastDate = h.date;
    });
}

// ---------------------------------------------------------------- Review settings
async function saveReviewSetting() {
    const value = document.getElementById('reviewNewFiles').checked;
    await fetch('/api/review-settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ reviewNewFiles: value })
    });
}

async function loadReviewSetting() {
    try {
        const res = await fetch('/api/review-settings');
        document.getElementById('reviewNewFiles').checked = (await res.json()).reviewNewFiles;
    } catch (e) {}
}
document.addEventListener('DOMContentLoaded', loadReviewSetting);

// 5. Poll for Pending Human-in-the-Loop File Approvals every 2 seconds
setInterval(async () => {
    try {
        const res = await fetch('/api/approvals');
        const pending = (await res.json()).filter(p => !handledApprovals.has(p.id));
        const badge = document.getElementById('approvalBadge');

        if (pending.length > 0) {
            badge.classList.remove('hidden');
            badge.innerText = `${pending.length} Pending Approval(s)`;
            if (!activeApproval || activeApproval.id !== pending[0].id) {
                activeApproval = pending[0];
                openApprovalModal();
            }
        } else {
            badge.classList.add('hidden');
            activeApproval = null;
        }
    } catch (e) {}
}, 2000);

function openApprovalModal() {
    if (!activeApproval) return;
    const isNew = activeApproval.newFile;
    document.getElementById('approvalTitle').innerText = isNew ? 'Review new file' : 'Review change';
    document.getElementById('approvalFilePath').innerText = activeApproval.relativeFilePath;
    document.getElementById('approvalChangeId').innerText = 'ID: ' + activeApproval.id;
    document.getElementById('existingCodeBox').innerText = isNew ? '(new file - nothing saved yet)' : activeApproval.existingContent;
    document.getElementById('proposedCodeBox').value = activeApproval.proposedContent;
    document.getElementById('approvalError').innerText = '';
    onApprovalEdit();
    document.getElementById('approvalModal').classList.remove('hidden');
}

function isApprovalEdited() {
    return activeApproval && document.getElementById('proposedCodeBox').value !== activeApproval.proposedContent;
}

function onApprovalEdit() {
    const edited = isApprovalEdited();
    document.getElementById('approvalEditedBadge').classList.toggle('hidden', !edited);
    document.getElementById('approvalResetBtn').disabled = !edited;
    document.getElementById('approvalSaveBtn').innerText = edited ? 'Save my edited version' : 'Approve & Save';
}

function resetApprovalEdit() {
    if (!activeApproval) return;
    document.getElementById('proposedCodeBox').value = activeApproval.proposedContent;
    document.getElementById('approvalError').innerText = '';
    onApprovalEdit();
}

// Tab inserts 4 spaces instead of leaving the editor
function editorKeys(e) {
    if (e.key !== 'Tab') return;
    e.preventDefault();
    const t = e.target, start = t.selectionStart, end = t.selectionEnd;
    t.value = t.value.substring(0, start) + '    ' + t.value.substring(end);
    t.selectionStart = t.selectionEnd = start + 4;
    onApprovalEdit();
}

async function submitApproval(approve) {
    if (!activeApproval) return;
    const id = activeApproval.id;
    const file = activeApproval.relativeFilePath;
    const edited = approve && isApprovalEdited();
    const body = edited ? JSON.stringify({ content: document.getElementById('proposedCodeBox').value }) : null;
    try {
        const res = await fetch(`/api/approvals/${id}?approve=${approve}`, {
            method: 'POST',
            headers: body ? { 'Content-Type': 'application/json' } : {},
            body
        });
        const data = await res.json();
        if (!res.ok || data.error) {
            // e.g. edited XML is not well-formed: keep the dialog open so the user can fix it
            document.getElementById('approvalError').innerText = data.error || res.statusText;
            return;
        }
        handledApprovals.add(id);   // stop the 2s poller from re-opening the same request
        document.getElementById('approvalModal').classList.add('hidden');
        activeApproval = null;
        if (!data.resolved) {
            alertActivity(`Approval ${id} for ${file} was no longer pending (it may have timed out after 10 min).`);
        } else {
            alertActivity(`${approve ? (edited ? 'Saved your edited version of' : 'Approved') : 'Rejected'} ${file}. The agent continues; watch the activity below.`);
        }
    } catch (err) {
        document.getElementById('approvalError').innerText = 'Could not send your decision: ' + err.message;
    }
}

function alertActivity(msg) {
    const out = document.getElementById('pipelineOutput');
    if (out) out.innerText += `\n>>> ${msg}\n`;
}

// Live agent activity feed (LLM calls, tool calls, approvals)
async function startActivityFeed(out) {
    try {
        const res = await fetch('/api/activity?after=0');
        activitySeq = (await res.json()).lastSeq;   // only show entries from this run
    } catch (e) { activitySeq = 0; }
    out.dataset.activity = '';
    stopActivityFeed();
    activityTimer = setInterval(async () => {
        try {
            const res = await fetch('/api/activity?after=' + activitySeq);
            const data = await res.json();
            data.entries.forEach(e => {
                const line = `[${e.time}] ${e.message}\n`;
                out.innerText += line;
                out.dataset.activity += line;
                activitySeq = e.seq;
            });
            if (data.entries.length) out.scrollTop = out.scrollHeight;
        } catch (e) {}
    }, 2000);
}

function stopActivityFeed() {
    if (activityTimer) clearInterval(activityTimer);
    activityTimer = null;
}

function escapeHtml(str) {
    return String(str ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

function getLiveLlmConfig() {
    return {
        provider: document.getElementById('llmProvider').value,
        modelName: document.getElementById('llmModelName').value.trim(),
        baseUrl: document.getElementById('llmBaseUrl').value.trim(),
        apiKey: document.getElementById('llmApiKey').value.trim(),
        temperature: parseFloat(document.getElementById('llmTemperature').value || '0.2'),
        ragEnabled: document.getElementById('llmRagEnabled').checked,
        embeddingSource: document.getElementById('llmEmbeddingSource').value,
        claudeReadAccess: document.getElementById('llmClaudeReadAccess').checked
    };
}

// Explains what RAG will do for the selected provider / embedding source
function updateRagHint() {
    const provider = document.getElementById('llmProvider').value;
    const source = document.getElementById('llmEmbeddingSource').value;
    const box = document.getElementById('llmRagEnabled');
    const hint = document.getElementById('llmRagHint');
    document.getElementById('claudeReadAccessRow').classList.toggle('hidden', provider !== 'CLAUDE_CODE');

    const providerEmbedding = {
        GEMINI: 'gemini-embedding-001',
        OPENAI: 'text-embedding-3-small',
        OLLAMA: 'nomic-embed-text (run once: ollama pull nomic-embed-text)'
    }[provider];
    const embedding = source === 'LOCAL' ? 'the built-in all-MiniLM-L6-v2 model (no API calls)'
        : source === 'OLLAMA' ? 'Ollama nomic-embed-text (run once: ollama pull nomic-embed-text)'
        : providerEmbedding;

    if (!embedding) {
        hint.style.color = '#b45309';
        hint.innerText = 'Claude Code has no embedding API. Choose "Built-in (local)" embeddings to use RAG with Claude Code.';
        return;
    }
    if (source === 'LOCAL' && window.localEmbeddingError) {
        hint.style.color = '#b91c1c';
        hint.innerText = 'Built-in embeddings could not start on this computer: ' + window.localEmbeddingError
            + ' Agents run without RAG until this is fixed (or pick another embeddings option).';
        return;
    }
    hint.style.color = '#64748b';
    hint.innerText = box.checked
        ? `On: project files are indexed with ${embedding}. If indexing fails, the run continues without RAG.`
        : 'Off: agents run without retrieved context (faster start; may duplicate existing locators/methods).';
}


// ---------------------------------------------------------------- Projects (per user)
async function loadProjects(selectTabIfNone) {
    try {
        const res = await fetch('/api/projects');
        const data = await res.json();
        document.getElementById('globalProjectPath').value = data.activeValid ? data.active : '';
        const parent = document.getElementById('newProjectParent');
        if (parent && !parent.value) parent.value = data.defaultParent;
        const info = document.getElementById('environmentInfo');
        if (info) info.innerText = data.environment;

        const ul = document.getElementById('recentProjects');
        if (ul) {
            ul.innerHTML = '';
            if (!data.recent.length) ul.innerHTML = '<li style="color:#64748b;">No projects yet.</li>';
            data.recent.forEach(r => {
                const li = document.createElement('li');
                li.style.cssText = 'padding:6px 8px; border-radius:6px; cursor:pointer;' + (r.path === data.active ? 'background:#e0e7ff; font-weight:600;' : '');
                li.innerText = (r.valid ? '' : '[missing] ') + r.path + (r.path === data.active ? '  (active)' : '');
                if (r.valid) li.onclick = () => openProjectPath(r.path);
                ul.appendChild(li);
            });
        }
        if (selectTabIfNone && !data.activeValid) switchTab('projects');
    } catch (e) {}
}

async function createProject() {
    const status = document.getElementById('createProjectStatus');
    status.style.color = '#64748b';
    status.innerText = 'Creating project...';
    try {
        const res = await fetch('/api/projects/create', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                name: document.getElementById('newProjectName').value.trim(),
                parentFolder: document.getElementById('newProjectParent').value.trim(),
                appUrl: document.getElementById('newProjectUrl').value.trim()
            })
        });
        const data = await res.json();
        if (!res.ok || data.error) throw new Error(data.error || res.statusText);
        status.style.color = '#059669';
        status.innerText = 'Created and selected: ' + data.active;
        const url = document.getElementById('newProjectUrl').value.trim();
        if (url && document.getElementById('appUrl')) document.getElementById('appUrl').value = url;
        loadProjects();
    } catch (err) {
        status.style.color = '#b91c1c';
        status.innerText = err.message;
    }
}

async function openProjectPath(path) {
    const status = document.getElementById('openProjectStatus');
    if (!path || !path.trim()) return;
    try {
        const res = await fetch('/api/projects/open', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: path.trim() })
        });
        const data = await res.json();
        if (!res.ok || data.error) throw new Error(data.error || res.statusText);
        if (status) { status.style.color = '#059669'; status.innerText = 'Active project: ' + data.active; }
        loadProjects();
    } catch (err) {
        if (status) { status.style.color = '#b91c1c'; status.innerText = err.message; }
        else alert(err.message);
        loadProjects();
    }
}

document.addEventListener('DOMContentLoaded', () => loadProjects(true));
