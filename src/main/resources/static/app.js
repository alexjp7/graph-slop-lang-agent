// ============================================
// LLM Orchestration — LangGraph4j Chat Client
// Dynamic flow graph + SSE events
// ============================================

const API = '/api';
let conversationId = null;
let isProcessing = false;
let eventSource = null;
let currentAgentToolsEl = null; // tracks where to append tool nodes

// DOM refs
const chatForm = document.getElementById('chat-form');
const messageInput = document.getElementById('message-input');
const sendBtn = document.getElementById('send-btn');
const messagesContainer = document.getElementById('messages-container');
const welcomeScreen = document.getElementById('welcome-screen');
const conversationIdEl = document.getElementById('conversation-id');
const sidebarToggle = document.getElementById('sidebar-toggle');
const sidebar = document.getElementById('sidebar');
const newChatBtn = document.getElementById('new-chat-btn');
const eventLog = document.getElementById('event-log');
const flowBranch = document.getElementById('fg-branch');

// Agent icons
const AGENT_ICONS = { risk: '⚡', incident: '🔥', task: '📋' };
const AGENT_LABELS = { risk: 'Risk Agent', incident: 'Incident Agent', task: 'Task Agent' };

// ============================================
// Chat Logic
// ============================================

chatForm.addEventListener('submit', (e) => { e.preventDefault(); sendMessage(); });

messageInput.addEventListener('input', () => {
    sendBtn.disabled = !messageInput.value.trim() || isProcessing;
    autoResize();
});

messageInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey) {
        e.preventDefault();
        if (!sendBtn.disabled) sendMessage();
    }
});

document.querySelectorAll('.quick-action').forEach(btn => {
    btn.addEventListener('click', () => {
        messageInput.value = btn.dataset.message;
        sendMessage();
    });
});

newChatBtn.addEventListener('click', resetChat);
sidebarToggle?.addEventListener('click', () => sidebar.classList.toggle('open'));

function sendMessage() {
    const text = messageInput.value.trim();
    if (!text || isProcessing) return;

    if (welcomeScreen) welcomeScreen.style.display = 'none';

    appendMessage('user', text);
    messageInput.value = '';
    autoResize();
    setProcessing(true);
    resetFlowGraph();
    clearEventLog();

    // Activate start
    setFlowState('fg-start', 'active');
    setConnectorState('fc-start', 'active');

    fetch(`${API}/chat/async`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ conversationId, message: text })
    })
    .then(r => r.json())
    .then(data => {
        conversationId = data.conversationId;
        conversationIdEl.textContent = conversationId.substring(0, 8) + '…';
        connectSSE(conversationId);
    })
    .catch(err => {
        console.error('Chat error:', err);
        appendMessage('assistant', 'Failed to connect to the server.', []);
        setProcessing(false);
        resetFlowGraph();
    });
}

// ============================================
// SSE Graph Events
// ============================================

function connectSSE(convId) {
    if (eventSource) eventSource.close();
    eventSource = new EventSource(`${API}/graph/events/${convId}`);
    const processingEl = showProcessingIndicator();

    eventSource.addEventListener('NODE_START', (e) => {
        const event = JSON.parse(e.data);
        if (event.node === 'orchestrator') {
            setFlowState('fg-orchestrator', 'active');
            setFlowStatus('fg-orchestrator-status', 'analyzing…', 'running');
        } else if (event.node === 'synthesizer') {
            document.getElementById('fc-synth').style.display = '';
            document.getElementById('fg-synthesizer').style.display = '';
            setFlowState('fg-synthesizer', 'active');
            setFlowStatus('fg-synthesizer-status', 'running', 'running');
        } else if (event.node === 'direct_response') {
            addDirectResponseNode();
        } else if (event.node === 'clarification') {
            addClarificationNode();
        }
        addEventLogEntry('node-start', event.detail || `${event.node} started`);
        updateProcessingText(processingEl, event.detail || `Processing: ${event.node}`);
    });

    eventSource.addEventListener('NODE_COMPLETE', (e) => {
        const event = JSON.parse(e.data);
        if (event.node === 'orchestrator') {
            setFlowState('fg-orchestrator', 'done');
            setFlowStatus('fg-orchestrator-status', '✓', 'complete');
            setConnectorState('fc-orchestrator', 'done');
        } else if (event.node === 'synthesizer') {
            setFlowState('fg-synthesizer', 'done');
            setFlowStatus('fg-synthesizer-status', '✓', 'complete');
        } else if (event.node === 'direct_response') {
            const el = document.getElementById('fg-direct');
            if (el) { el.classList.remove('active'); el.classList.add('done'); }
        } else if (event.node === 'clarification') {
            const el = document.getElementById('fg-clarify');
            if (el) { el.classList.remove('active', 'clarify'); el.classList.add('done'); }
        }
        addEventLogEntry('node-complete', `${event.node} ✓`);
    });

    eventSource.addEventListener('ROUTING', (e) => {
        const event = JSON.parse(e.data);
        const agents = event.agentsSelected || [];
        if (agents.length > 0) {
            addEventLogEntry('routing', `Routing → ${agents.join(' → ')}`);
        } else {
            addEventLogEntry('routing', 'Routing → direct response');
        }
        updateProcessingText(processingEl, event.detail || 'Planning complete');
    });

    eventSource.addEventListener('CLARIFICATION', (e) => {
        const event = JSON.parse(e.data);
        addEventLogEntry('clarification', `Needs clarification: ${event.detail}`);
        updateProcessingText(processingEl, 'Asking for clarification…');
    });

    eventSource.addEventListener('AGENT_START', (e) => {
        const event = JSON.parse(e.data);
        const agentName = event.currentAgent;
        addAgentNode(agentName, event.agentIndex, event.agentTotal);
        addEventLogEntry('agent-start', `${agentName} agent (${event.agentIndex}/${event.agentTotal})`);
        updateProcessingText(processingEl, `Running ${agentName} agent (${event.agentIndex}/${event.agentTotal})`);
    });

    eventSource.addEventListener('AGENT_COMPLETE', (e) => {
        const event = JSON.parse(e.data);
        const agentName = event.currentAgent;
        completeAgentNode(agentName);
        // Mark all active tools as done
        markToolsDone(agentName);
        addEventLogEntry('agent-complete', `${agentName} agent ✓`);
    });

    eventSource.addEventListener('TOOL_CALL', (e) => {
        const event = JSON.parse(e.data);
        addToolNode(event.currentAgent, event.detail);
        addEventLogEntry('tool-call', event.detail);
        updateProcessingText(processingEl, event.detail);
    });

    eventSource.addEventListener('COMPLETE', (e) => {
        const event = JSON.parse(e.data);
        const agents = event.agentsSelected || [];

        setConnectorState('fc-end', 'done');
        setFlowState('fg-end', 'done');
        setFlowState('fg-start', 'done');
        setConnectorState('fc-start', 'done');
        addEventLogEntry('complete', 'Processing complete ✓');

        removeProcessingIndicator(processingEl);

        const isClarification = !!document.getElementById('fg-clarify');
        appendMessage('assistant', event.response, agents, isClarification);
        setProcessing(false);
        eventSource.close();
        eventSource = null;
    });

    eventSource.addEventListener('ERROR', (e) => {
        const event = JSON.parse(e.data);
        addEventLogEntry('error', event.detail);
        removeProcessingIndicator(processingEl);
        appendMessage('assistant', `Error: ${event.detail}`, []);
        setProcessing(false);
        eventSource.close();
        eventSource = null;
    });

    eventSource.onerror = () => {
        if (isProcessing) {
            setTimeout(() => {
                if (isProcessing) {
                    removeProcessingIndicator(processingEl);
                    addEventLogEntry('error', 'SSE connection lost');
                    fetchFallbackResponse(convId);
                }
            }, 2000);
        }
    };
}

function fetchFallbackResponse(convId) {
    fetch(`${API}/chat`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ conversationId: convId, message: '(reconnect)' })
    })
    .then(r => r.json())
    .then(data => {
        appendMessage('assistant', data.response, data.agentsUsed || []);
        setProcessing(false);
    })
    .catch(() => {
        appendMessage('assistant', 'Connection lost. Please try again.', []);
        setProcessing(false);
    });
}

// ============================================
// Dynamic Flow Graph Building
// ============================================

function addAgentNode(agentName, index, total) {
    const branch = document.getElementById('fg-branch');
    const icon = AGENT_ICONS[agentName] || '⚙️';
    const label = AGENT_LABELS[agentName] || agentName;

    // Add connector if not first item
    if (branch.children.length > 0) {
        const conn = document.createElement('div');
        conn.className = 'flow-connector active';
        branch.appendChild(conn);
    }

    // Agent node
    const node = document.createElement('div');
    node.className = `flow-node flow-agent agent-${agentName} active`;
    node.id = `fg-agent-${agentName}`;
    node.innerHTML = `
        <span class="flow-icon">${icon}</span>
        <span class="flow-name">${label}</span>
        <span class="flow-status running">${index}/${total}</span>
    `;
    branch.appendChild(node);

    // Tool container for this agent
    const tools = document.createElement('div');
    tools.className = 'flow-tools';
    tools.id = `fg-tools-${agentName}`;
    branch.appendChild(tools);
    currentAgentToolsEl = tools;
}

function completeAgentNode(agentName) {
    const node = document.getElementById(`fg-agent-${agentName}`);
    if (node) {
        node.classList.remove('active');
        node.classList.add('done');
        const status = node.querySelector('.flow-status');
        if (status) { status.textContent = '✓'; status.className = 'flow-status complete'; }
    }
    currentAgentToolsEl = null;
}

function addToolNode(agentName, detail) {
    const toolsContainer = document.getElementById(`fg-tools-${agentName}`) || currentAgentToolsEl;
    if (!toolsContainer) return;

    // Mark previous tools as done
    toolsContainer.querySelectorAll('.flow-tool.active').forEach(t => {
        t.classList.remove('active');
        t.classList.add('done');
    });

    // Parse tool detail — format is "🔧 ClassName.methodName — description"
    let toolLabel = detail;
    if (detail.startsWith('🔧 ')) {
        const parts = detail.substring(2).trim().split(' — ');
        toolLabel = parts[0]; // ClassName.methodName
    }

    const tool = document.createElement('div');
    tool.className = 'flow-tool active';
    tool.innerHTML = `<span class="flow-tool-icon">🔧</span><span>${toolLabel}</span>`;
    toolsContainer.appendChild(tool);
}

function markToolsDone(agentName) {
    const toolsContainer = document.getElementById(`fg-tools-${agentName}`);
    if (toolsContainer) {
        toolsContainer.querySelectorAll('.flow-tool.active').forEach(t => {
            t.classList.remove('active');
            t.classList.add('done');
        });
    }
}

function addDirectResponseNode() {
    const branch = document.getElementById('fg-branch');
    const node = document.createElement('div');
    node.className = 'flow-node flow-direct active';
    node.id = 'fg-direct';
    node.innerHTML = `
        <span class="flow-icon">💬</span>
        <span class="flow-name">Direct Response</span>
        <span class="flow-status running">…</span>
    `;
    branch.appendChild(node);
}

function addClarificationNode() {
    const branch = document.getElementById('fg-branch');
    const node = document.createElement('div');
    node.className = 'flow-node flow-clarify clarify';
    node.id = 'fg-clarify';
    node.innerHTML = `
        <span class="flow-icon">❓</span>
        <span class="flow-name">Clarification Needed</span>
        <span class="flow-status running">…</span>
    `;
    branch.appendChild(node);
}

// ============================================
// Flow Graph State Helpers
// ============================================

function setFlowState(elementId, state) {
    const el = document.getElementById(elementId);
    if (!el) return;
    el.classList.remove('active', 'done', 'clarify');
    el.classList.add(state);
}

function setConnectorState(elementId, state) {
    const el = document.getElementById(elementId);
    if (!el) return;
    el.classList.remove('active', 'done');
    el.classList.add(state);
}

function setFlowStatus(elementId, text, cssClass) {
    const el = document.getElementById(elementId);
    if (!el) return;
    el.textContent = text;
    el.className = `flow-status ${cssClass || ''}`;
}

function resetFlowGraph() {
    // Reset static nodes
    ['fg-start', 'fg-orchestrator', 'fg-synthesizer', 'fg-end'].forEach(id => {
        const el = document.getElementById(id);
        if (el) el.classList.remove('active', 'done', 'clarify');
    });
    ['fc-start', 'fc-orchestrator', 'fc-synth', 'fc-end'].forEach(id => {
        const el = document.getElementById(id);
        if (el) el.classList.remove('active', 'done');
    });
    // Hide synthesizer
    document.getElementById('fc-synth').style.display = 'none';
    document.getElementById('fg-synthesizer').style.display = 'none';
    // Clear statuses
    setFlowStatus('fg-orchestrator-status', '', '');
    setFlowStatus('fg-synthesizer-status', '', '');
    // Clear dynamic branch
    flowBranch.innerHTML = '';
    currentAgentToolsEl = null;
}

// ============================================
// Event Log
// ============================================

function clearEventLog() {
    eventLog.innerHTML = '';
}

function addEventLogEntry(type, text) {
    const empty = eventLog.querySelector('.event-log-empty');
    if (empty) empty.remove();

    const item = document.createElement('div');
    item.className = 'event-item';
    const now = new Date();
    const timeStr = now.toLocaleTimeString('en-US', { hour12: false, hour: '2-digit', minute: '2-digit', second: '2-digit' });
    item.innerHTML = `
        <span class="event-dot ${type}"></span>
        <span class="event-text">${text}</span>
        <span class="event-time">${timeStr}</span>
    `;
    eventLog.appendChild(item);
    eventLog.scrollTop = eventLog.scrollHeight;
}

// ============================================
// Message Rendering
// ============================================

function appendMessage(role, text, agents = [], isClarification = false) {
    const div = document.createElement('div');
    div.className = `message message-${role}`;

    if (role === 'assistant') {
        let badgesHtml = '';
        if (isClarification) {
            badgesHtml = '<div class="message-agents"><span class="agent-badge clarification">❓ clarification</span></div>';
        } else if (agents && agents.length > 0) {
            badgesHtml = `<div class="message-agents">${
                agents.map(a => `<span class="agent-badge ${a}">${a}</span>`).join('')
            }</div>`;
        }
        div.innerHTML = `<div class="message-content">${badgesHtml}${marked.parse(text || '')}</div>`;
    } else {
        div.innerHTML = `<div class="message-content">${escapeHtml(text)}</div>`;
    }
    messagesContainer.appendChild(div);
    messagesContainer.scrollTop = messagesContainer.scrollHeight;
}

function showProcessingIndicator() {
    const div = document.createElement('div');
    div.className = 'message-processing';
    div.innerHTML = `
        <div class="processing-dots"><span></span><span></span><span></span></div>
        <span class="processing-text">Starting orchestration…</span>
    `;
    messagesContainer.appendChild(div);
    messagesContainer.scrollTop = messagesContainer.scrollHeight;
    return div;
}

function updateProcessingText(el, text) {
    if (!el) return;
    const t = el.querySelector('.processing-text');
    if (t) t.textContent = text;
}

function removeProcessingIndicator(el) {
    if (el && el.parentNode) el.parentNode.removeChild(el);
}

// ============================================
// Utilities
// ============================================

function setProcessing(state) {
    isProcessing = state;
    sendBtn.disabled = state || !messageInput.value.trim();
    messageInput.disabled = state;
    if (!state) messageInput.focus();
}

function resetChat() {
    conversationId = null;
    conversationIdEl.textContent = '';
    messagesContainer.innerHTML = '';
    if (welcomeScreen) {
        messagesContainer.appendChild(welcomeScreen);
        welcomeScreen.style.display = '';
    }
    resetFlowGraph();
    clearEventLog();
    eventLog.innerHTML = '<div class="event-log-empty">Events will appear here during processing</div>';
    if (eventSource) { eventSource.close(); eventSource = null; }
    setProcessing(false);
}

function autoResize() {
    messageInput.style.height = 'auto';
    messageInput.style.height = Math.min(messageInput.scrollHeight, 120) + 'px';
}

function escapeHtml(text) {
    const d = document.createElement('div');
    d.textContent = text;
    return d.innerHTML;
}
