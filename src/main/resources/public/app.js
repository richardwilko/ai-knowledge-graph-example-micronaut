(() => {
  mermaid.initialize({
    startOnLoad: false,
    securityLevel: 'loose',
    theme: 'dark',
    flowchart: {
      curve: 'basis',
      nodeSpacing: 46,
      rankSpacing: 72,
      padding: 14,
      htmlLabels: true
    },
    themeVariables: {
      darkMode: true,
      background: '#0b1120',
      primaryColor: '#1e293b',
      primaryTextColor: '#f8fafc',
      lineColor: '#64748b',
      edgeLabelBackground: '#0f172a',
      fontFamily: 'Inter, system-ui, sans-serif'
    }
  });

  const PRESETS = {
    timing: {
      dataset: 'orders',
      field: 'shipping_cost',
      stillNull: false,
      refPresent: true,
      internalBad: false,
      feedHealthy: true,
      maintenance: false,
      notes: 'Value was null at 16:00 batch, but populated in the 16:05 snapshot.'
    },
    missing_ref: {
      dataset: 'orders',
      field: 'sku',
      stillNull: true,
      refPresent: false,
      internalBad: false,
      feedHealthy: true,
      maintenance: false,
      notes: 'New product item not yet loaded into product_catalog.'
    },
    bad_internal: {
      dataset: 'orders',
      field: 'shipping_cost',
      stillNull: true,
      refPresent: true,
      internalBad: true,
      feedHealthy: true,
      maintenance: false,
      notes: 'Legacy checkout service sent corrupted payload with null shipping cost.'
    },
    feed_outage: {
      dataset: 'orders',
      field: 'shipping_cost',
      stillNull: true,
      refPresent: true,
      internalBad: false,
      feedHealthy: false,
      maintenance: false,
      notes: 'Upstream carrier rate feed is currently degraded/delayed.'
    },
    maintenance: {
      dataset: 'orders',
      field: 'shipping_cost',
      stillNull: true,
      refPresent: true,
      internalBad: false,
      feedHealthy: true,
      maintenance: true,
      notes: 'Planned warehouse maintenance window — shipping_cost is expected to be null during batch.'
    }
  };

  const state = {
    nodes: [],
    edges: [],
    nodeMap: new Map(),
    mermaidIdToNodeId: new Map(),
    lastMermaidSource: '',
    traceNodeIds: new Set(),
    traceEdgePairs: new Set(),
    activeRun: null,
    traceByStepId: new Map(),
    selectedNodeId: null,
    includeDomain: false,
    panX: 0,
    panY: 0,
    zoom: 1.5,
    userAdjustedView: false,
    panning: false,
    lastMouseX: 0,
    lastMouseY: 0,
    renderSeq: 0
  };

  const viewport = document.getElementById('mermaid-viewport');
  const stage = document.getElementById('mermaid-stage');

  async function api(path, options = {}) {
    const res = await fetch(path, {
      headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
      ...options
    });
    if (!res.ok) {
      const txt = await res.text();
      throw new Error(`HTTP ${res.status}: ${txt}`);
    }
    return res.json();
  }

  async function refreshAll() {
    const [status, snapshot, proposals, runs] = await Promise.all([
      api('/api/status'),
      api(`/api/graph?includeDomain=${state.includeDomain}`),
      api('/api/proposals'),
      api('/api/runs')
    ]);

    document.getElementById('engine-subtitle').textContent = status.graphEngine;
    document.getElementById('version-badge').textContent = `Playbook v${status.playbookVersion}`;

    const aiBadge = document.getElementById('ai-badge');
    aiBadge.textContent = status.llmAvailable ? status.llmProvider : `${status.llmProvider} (Offline)`;
    aiBadge.className = `pill ${status.llmAvailable ? 'pill-live' : 'pill-muted'}`;

    document.getElementById('stats-badge').textContent =
      `${status.activeSteps} Active Steps · ${status.proposedSteps} Proposed · ${status.totalRuns} Runs`;

    const hintBanner = document.getElementById('ai-hint-banner');
    if (!status.llmAvailable && status.llmHint) {
      hintBanner.textContent = status.llmHint;
      hintBanner.classList.remove('hidden');
    } else {
      hintBanner.classList.add('hidden');
    }

    const pendingCount = status.pendingProposals;
    const countBadge = document.getElementById('proposal-count-badge');
    countBadge.textContent = pendingCount;
    countBadge.classList.toggle('hidden', pendingCount === 0);

    state.nodes = snapshot.nodes || [];
    state.nodeMap = new Map(state.nodes.map(n => [n.id, n]));
    state.edges = (snapshot.edges || []).filter(e => state.nodeMap.has(e.source) && state.nodeMap.has(e.target));

    await renderMermaidGraph();
    renderProposals(proposals);
    renderRuns(runs);
  }

  // --- Static Mermaid Diagram Generation & Rendering ---
  function sanitizeId(rawId) {
    return 'n_' + rawId.replace(/[^a-zA-Z0-9_]/g, '_');
  }

  function escapeMermaidLabel(str) {
    return String(str || '').replace(/"/g, "'").replace(/</g, '&lt;').replace(/>/g, '&gt;');
  }

  function buildMermaidSource() {
    state.mermaidIdToNodeId.clear();
    const lines = ['flowchart LR'];

    // Node class definitions
    lines.push('  classDef BreakType fill:#831843,stroke:#f472b6,color:#fdf2f8,stroke-width:2px');
    lines.push('  classDef MCP_TOOL fill:#0c4a6e,stroke:#38bdf8,color:#e0f2fe,stroke-width:2px');
    lines.push('  classDef LLM fill:#4c1d95,stroke:#a78bfa,color:#f5f3ff,stroke-width:2px');
    lines.push('  classDef OUTCOME fill:#064e3b,stroke:#34d399,color:#ecfdf5,stroke-width:2px');
    lines.push('  classDef Dataset fill:#1e293b,stroke:#94a3b8,color:#e2e8f0,stroke-width:1.5px');
    lines.push('  classDef Field fill:#0f172a,stroke:#64748b,color:#cbd5e1,stroke-width:1.5px');
    lines.push('  classDef PROPOSED fill:#451a03,stroke:#f59e0b,color:#fef3c7,stroke-width:2.5px,stroke-dasharray:6 4');
    lines.push('  classDef TRACED stroke:#22c55e,stroke-width:5px');
    lines.push('  classDef DIMMED opacity:0.22');
    lines.push('  classDef SELECTED stroke:#ffffff,stroke-width:4px');

    const playbookNodes = state.nodes.filter(n => n.label !== 'Dataset' && n.label !== 'Field');
    const domainNodes = state.nodes.filter(n => n.label === 'Dataset' || n.label === 'Field');

    for (const n of playbookNodes) {
      lines.push('  ' + formatNodeDecl(n));
    }

    if (domainNodes.length > 0) {
      lines.push('  subgraph Domain_KG["Domain Knowledge Graph"]');
      for (const n of domainNodes) {
        lines.push('    ' + formatNodeDecl(n));
      }
      lines.push('  end');
      lines.push('  style Domain_KG fill:#0f172a,stroke:#334155,color:#94a3b8,stroke-dasharray:4 4');
    }

    const hasTrace = state.traceNodeIds.size > 0;
    const linkStyles = [];
    state.edges.forEach((e, idx) => {
      const src = sanitizeId(e.source);
      const tgt = sanitizeId(e.target);
      const isProposed = e.status === 'PROPOSED';
      const isTraced = state.traceEdgePairs.has(`${e.source}->${e.target}`);
      const label = escapeMermaidLabel(isProposed ? `[PROPOSED] ${e.expr}` : e.expr);

      if (isProposed) {
        lines.push(`  ${src} -. "${label}" .-> ${tgt}`);
        linkStyles.push(`  linkStyle ${idx} stroke:#f59e0b,stroke-width:2.5px`);
      } else if (isTraced) {
        lines.push(`  ${src} ==>|"✓ ${label}"| ${tgt}`);
        linkStyles.push(`  linkStyle ${idx} stroke:#22c55e,stroke-width:5px`);
      } else {
        lines.push(`  ${src} -->|"${label}"| ${tgt}`);
        linkStyles.push(
          hasTrace
            ? `  linkStyle ${idx} stroke:#475569,stroke-width:1.2px,opacity:0.2`
            : `  linkStyle ${idx} stroke:#64748b,stroke-width:1.5px`
        );
      }
    });

    for (const n of state.nodes) {
      const mid = sanitizeId(n.id);
      const cls = n.status === 'PROPOSED' ? 'PROPOSED' : (n.kind || n.label);
      lines.push(`  class ${mid} ${cls}`);
      if (state.traceNodeIds.has(n.id)) {
        lines.push(`  class ${mid} TRACED`);
      } else if (hasTrace && n.status !== 'PROPOSED') {
        lines.push(`  class ${mid} DIMMED`);
      }
      if (state.selectedNodeId === n.id) {
        lines.push(`  class ${mid} SELECTED`);
      }
    }

    lines.push(...linkStyles);
    return lines.join('\n');
  }

  function formatNodeDecl(n) {
    const mid = sanitizeId(n.id);
    state.mermaidIdToNodeId.set(mid, n.id);
    const badge = n.status === 'PROPOSED' ? 'PROPOSED · ' + n.kind : (n.kind || n.label);
    const sub = n.toolName && n.kind === 'MCP_TOOL' ? `<br/><small>${escapeMermaidLabel(n.toolName)}</small>` : '';
    const title = `<b>${escapeMermaidLabel(n.name)}</b><br/><small>${escapeMermaidLabel(badge)}</small>${sub}`;

    if (n.label === 'BreakType') return `${mid}(["${title}"])`;
    if (n.kind === 'OUTCOME') return `${mid}[["${title}"]]`;
    if (n.kind === 'LLM') return `${mid}{{"${title}"}}`;
    if (n.label === 'Dataset') return `${mid}[("${title}")]`;
    return `${mid}["${title}"]`;
  }

  async function renderMermaidGraph() {
    const src = buildMermaidSource();
    state.lastMermaidSource = src;
    const renderId = `triage_graph_${++state.renderSeq}`;

    try {
      const { svg } = await mermaid.render(renderId, src);
      stage.innerHTML = svg;
      if (!state.userAdjustedView) {
        fitToViewport();
      } else {
        applyTransform();
      }

      // Wire click-to-inspect on every rendered Mermaid node
      stage.querySelectorAll('.node').forEach(el => {
        el.addEventListener('click', ev => {
          ev.stopPropagation();
          for (const [mid, nodeId] of state.mermaidIdToNodeId.entries()) {
            if (el.id && el.id.includes(mid)) {
              const node = state.nodeMap.get(nodeId);
              if (node) {
                inspectNode(node);
                switchTab('history');
                renderMermaidGraph();
              }
              break;
            }
          }
        });
      });
    } catch (err) {
      stage.innerHTML = `<pre class="code-block">Mermaid render error: ${escapeHtml(err.message)}\n\n${escapeHtml(src)}</pre>`;
    }
  }

  function applyTransform() {
    stage.style.transform = `translate(${state.panX}px, ${state.panY}px) scale(${state.zoom})`;
  }

  function fitToViewport() {
    const svgEl = stage.querySelector('svg');
    if (!svgEl) {
      applyTransform();
      return;
    }
    const vb = svgEl.viewBox && svgEl.viewBox.baseVal;
    const svgW = (vb && vb.width) || svgEl.getBoundingClientRect().width || 800;
    const svgH = (vb && vb.height) || svgEl.getBoundingClientRect().height || 400;
    svgEl.style.width = `${svgW}px`;
    svgEl.style.height = `${svgH}px`;
    const vpW = Math.max(300, viewport.clientWidth - 80);
    const vpH = Math.max(300, viewport.clientHeight - 100);
    const fitScale = Math.min(vpW / svgW, vpH / svgH);
    state.zoom = Math.max(1.25, Math.min(2.8, fitScale * 1.15));
    state.panX = 0;
    state.panY = 0;
    applyTransform();
  }

  // --- Pan & Zoom ---
  viewport.addEventListener('mousedown', e => {
    if (e.target.closest('.node')) return;
    state.panning = true;
    state.userAdjustedView = true;
    state.lastMouseX = e.clientX;
    state.lastMouseY = e.clientY;
  });

  window.addEventListener('mousemove', e => {
    if (!state.panning) return;
    state.panX += e.clientX - state.lastMouseX;
    state.panY += e.clientY - state.lastMouseY;
    state.lastMouseX = e.clientX;
    state.lastMouseY = e.clientY;
    applyTransform();
  });

  window.addEventListener('mouseup', () => {
    state.panning = false;
  });

  viewport.addEventListener('wheel', e => {
    e.preventDefault();
    state.userAdjustedView = true;
    const factor = e.deltaY < 0 ? 1.12 : 0.89;
    state.zoom = Math.max(0.4, Math.min(5.0, state.zoom * factor));
    applyTransform();
  }, { passive: false });

  document.getElementById('btn-zoom-in').addEventListener('click', () => {
    state.userAdjustedView = true;
    state.zoom = Math.min(5.0, state.zoom * 1.2);
    applyTransform();
  });

  document.getElementById('btn-zoom-out').addEventListener('click', () => {
    state.userAdjustedView = true;
    state.zoom = Math.max(0.4, state.zoom / 1.2);
    applyTransform();
  });

  document.getElementById('btn-reset-view').addEventListener('click', () => {
    state.userAdjustedView = false;
    fitToViewport();
  });

  document.getElementById('btn-copy-mermaid').addEventListener('click', async e => {
    const btn = e.target;
    await navigator.clipboard.writeText(state.lastMermaidSource);
    const prev = btn.textContent;
    btn.textContent = 'Copied!';
    setTimeout(() => { btn.textContent = prev; }, 1200);
  });

  // --- Progress Polling ---
  let progressTimer = null;
  function startProgressPolling(label) {
    const toast = document.getElementById('progress-toast');
    const text = document.getElementById('progress-text');
    text.textContent = label;
    toast.classList.remove('hidden');
    if (progressTimer) clearInterval(progressTimer);
    progressTimer = setInterval(async () => {
      try {
        const p = await api('/api/progress');
        if (p.active && p.message) text.textContent = p.message;
      } catch (_) {}
    }, 600);
  }
  function stopProgressPolling() {
    if (progressTimer) clearInterval(progressTimer);
    progressTimer = null;
    document.getElementById('progress-toast').classList.add('hidden');
  }

  // --- Tabs & Inspector ---
  function switchTab(tabName) {
    document.querySelectorAll('.tab').forEach(b => b.classList.toggle('active', b.dataset.tab === tabName));
    document.querySelectorAll('.tab-panel').forEach(p => p.classList.toggle('active', p.id === `tab-${tabName}`));
  }

  document.querySelectorAll('.tab').forEach(btn => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  function highlightPath(stepIds) {
    state.traceNodeIds = new Set(['break:NULL_VALUE', ...stepIds]);
    state.traceEdgePairs = new Set();
    if (stepIds.length > 0) {
      state.traceEdgePairs.add(`break:NULL_VALUE->${stepIds[0]}`);
    }
    for (let i = 0; i < stepIds.length - 1; i++) {
      state.traceEdgePairs.add(`${stepIds[i]}->${stepIds[i + 1]}`);
    }
    renderMermaidGraph();
  }

  function setActiveRunTrace(run) {
    state.activeRun = run || null;
    state.traceByStepId = new Map();
    const trace = (run && Array.isArray(run.trace)) ? run.trace : [];
    for (const t of trace) {
      state.traceByStepId.set(t.stepId, t);
    }
    highlightPath(trace.map(t => t.stepId));
    if (state.selectedNodeId && state.nodeMap.has(state.selectedNodeId)) {
      inspectNode(state.nodeMap.get(state.selectedNodeId));
    }
  }

  function prettyJson(raw) {
    if (!raw) return '';
    try {
      return JSON.stringify(JSON.parse(raw), null, 2);
    } catch (_) {
      return String(raw);
    }
  }

  function inspectNode(node) {
    state.selectedNodeId = node.id;
    const el = document.getElementById('node-inspector');
    const propsHtml = Object.entries(node.properties || {})
      .map(([k, v]) => `<div><strong>${escapeHtml(k)}:</strong> ${escapeHtml(String(v))}</div>`)
      .join('');

    let traceHtml = '';
    const traceStep = state.traceByStepId.get(node.id);
    if (node.label === 'BreakType' && state.activeRun) {
      traceHtml = `
        <div class="card stack" style="border-color:rgba(34,197,94,0.5)">
          <h3>Active Trace Input (${escapeHtml(state.activeRun.runId)})</h3>
          <div><strong>Dataset.Field:</strong> <code>${escapeHtml(state.activeRun.dataset)}.${escapeHtml(state.activeRun.field)}</code> (${escapeHtml(state.activeRun.recordKey)})</div>
          <div><strong>Playbook:</strong> v${state.activeRun.playbookVersion} · <strong>Outcome:</strong> <code>${escapeHtml(state.activeRun.outcome)}</code></div>
        </div>
      `;
    } else if (traceStep) {
      traceHtml = `
        <div class="card stack" style="border-color:rgba(34,197,94,0.5)">
          <h3>Trace Data · Hop #${traceStep.order} (${traceStep.elapsedMs}ms)</h3>
          <div><strong>Matched Expression:</strong> <code>${escapeHtml(traceStep.matchedExpr)}</code></div>
          <div class="muted">${escapeHtml(traceStep.detail)}</div>
          ${traceStep.inputJson ? `<div><strong>Input / Args:</strong><pre class="code-block" style="margin-top:4px;white-space:pre-wrap">${escapeHtml(prettyJson(traceStep.inputJson))}</pre></div>` : ''}
          ${traceStep.outputJson ? `<div><strong>Output / Payload:</strong><pre class="code-block" style="margin-top:4px;white-space:pre-wrap">${escapeHtml(prettyJson(traceStep.outputJson))}</pre></div>` : ''}
        </div>
      `;
    } else if (state.activeRun) {
      traceHtml = `<div class="muted">Not visited in active trace (${escapeHtml(state.activeRun.runId)}).</div>`;
    }

    el.innerHTML = `
      <div class="stack">
        <div><strong>${escapeHtml(node.name)}</strong> <span class="badge badge-${escapeHtml(node.kind)}">${escapeHtml(node.kind)}</span></div>
        <div class="muted">Vertex ID: <code>${escapeHtml(node.id)}</code> · Status: <strong>${escapeHtml(node.status)}</strong></div>
        ${traceHtml}
        <details ${traceStep ? '' : 'open'}>
          <summary class="field-label" style="cursor:pointer">Node Configuration &amp; Properties</summary>
          <div class="stack" style="margin-top:6px">${propsHtml}</div>
        </details>
      </div>
    `;
  }

  function renderProposals(proposals) {
    const el = document.getElementById('proposals-list');
    if (!proposals.length) {
      el.innerHTML = '<div class="muted">No proposals yet. Run one of the <strong>Novel</strong> break scenarios so the LLM node investigates and suggests a deterministic graph update!</div>';
      return;
    }

    el.innerHTML = proposals.map(p => `
      <div class="proposal-card ${p.status === 'PENDING' ? 'pending' : ''}">
        <div class="row space-between">
          <strong>${escapeHtml(p.summary)}</strong>
          <span class="badge badge-${escapeHtml(p.status)}">${escapeHtml(p.status)}</span>
        </div>
        <div class="muted">${escapeHtml(p.rationale)}</div>
        <div class="diff-box">
          + ${escapeHtml(p.fromStepId)} --[${escapeHtml(p.triggerExpr)}]--> <strong>${escapeHtml(p.proposedStepName)}</strong> (MCP: ${escapeHtml(p.proposedToolName)}, saveAs: ${escapeHtml(p.proposedSaveAs)})<br/>
          + --[${escapeHtml(p.successExpr)}]--> ${escapeHtml(p.successTargetStepId)}<br/>
          + --[${escapeHtml(p.fallbackExpr || 'default')}]--> ${escapeHtml(p.fallbackTargetStepId || 'step:llm-investigate')}
        </div>
        ${p.status === 'PENDING' ? `
          <div class="row">
            <button class="btn btn-success grow" data-approve="${escapeHtml(p.id)}">✓ Approve &amp; Promote</button>
            <button class="btn btn-danger" data-reject="${escapeHtml(p.id)}">✕ Reject</button>
          </div>
        ` : ''}
      </div>
    `).join('');

    el.querySelectorAll('[data-approve]').forEach(btn => {
      btn.addEventListener('click', async () => {
        btn.disabled = true;
        await api(`/api/proposals/${encodeURIComponent(btn.dataset.approve)}/approve`, { method: 'POST' });
        state.traceNodeIds.clear();
        state.traceEdgePairs.clear();
        await refreshAll();
      });
    });

    el.querySelectorAll('[data-reject]').forEach(btn => {
      btn.addEventListener('click', async () => {
        btn.disabled = true;
        await api(`/api/proposals/${encodeURIComponent(btn.dataset.reject)}/reject`, { method: 'POST' });
        await refreshAll();
      });
    });
  }

  function renderRuns(runs) {
    const el = document.getElementById('runs-list');
    if (!runs.length) {
      el.innerHTML = '<div class="muted">No break runs recorded yet.</div>';
      return;
    }
    el.innerHTML = runs.map(r => `
      <div class="run-item" data-run-id="${escapeHtml(r.runId)}" data-visited='${JSON.stringify(r.visitedStepIds || [])}'>
        <div class="row space-between">
          <strong>${escapeHtml(r.dataset)}.${escapeHtml(r.field)}</strong>
          <span class="pill ${r.llmCalls === 0 ? 'pill-live' : 'pill-llm'}">${r.mcpCalls} MCP · ${r.llmCalls} LLM · ${r.totalElapsedMs}ms</span>
        </div>
        <div class="muted" style="margin-top:4px">
          v${r.playbookVersion} → <strong>${escapeHtml(r.outcome)}</strong>
        </div>
        ${r.llmCalls > 0 ? `<button type="button" class="btn btn-small" style="margin-top:6px" data-propose-run="${escapeHtml(r.runId)}">✨ Propose Graph Update</button>` : ''}
      </div>
    `).join('');

    el.querySelectorAll('.run-item').forEach(item => {
      item.addEventListener('click', async ev => {
        if (ev.target.closest('[data-propose-run]')) return;
        try {
          const fullRun = await api(`/api/triage/runs/${encodeURIComponent(item.dataset.runId)}`);
          setActiveRunTrace(fullRun);
        } catch (_) {
          const ids = JSON.parse(item.dataset.visited || '[]');
          highlightPath(ids);
        }
      });
    });

    el.querySelectorAll('[data-propose-run]').forEach(btn => {
      btn.addEventListener('click', async ev => {
        ev.stopPropagation();
        await triggerProposalGeneration(btn.dataset.proposeRun, btn);
      });
    });
  }

  // --- Form & Controls ---
  document.querySelectorAll('[data-preset]').forEach(btn => {
    btn.addEventListener('click', () => {
      const p = PRESETS[btn.dataset.preset];
      if (!p) return;
      document.getElementById('ev-dataset').value = p.dataset;
      document.getElementById('ev-field').value = p.field;
      document.getElementById('ev-still-null').checked = p.stillNull;
      document.getElementById('ev-ref-present').checked = p.refPresent;
      document.getElementById('ev-internal-bad').checked = p.internalBad;
      document.getElementById('ev-feed-healthy').checked = p.feedHealthy;
      document.getElementById('ev-maintenance').checked = p.maintenance;
      document.getElementById('ev-notes').value = p.notes;
      document.getElementById('break-form').requestSubmit();
    });
  });

  document.getElementById('break-form').addEventListener('submit', async e => {
    e.preventDefault();
    const submitBtn = e.target.querySelector('button[type="submit"]');
    submitBtn.disabled = true;
    submitBtn.textContent = 'Running...';
    startProgressPolling('Walking active triage graph...');

    const payload = {
      breakType: 'NULL_VALUE',
      dataset: document.getElementById('ev-dataset').value.trim(),
      field: document.getElementById('ev-field').value.trim(),
      recordKey: 'ORD-' + Math.floor(10000 + Math.random() * 89999),
      stillNullInLatestSnapshot: document.getElementById('ev-still-null').checked,
      refDataPresent: document.getElementById('ev-ref-present').checked,
      internalCorruptionFlag: document.getElementById('ev-internal-bad').checked,
      upstreamFeedHealthy: document.getElementById('ev-feed-healthy').checked,
      maintenanceWindow: document.getElementById('ev-maintenance').checked,
      notes: document.getElementById('ev-notes').value.trim()
    };

    try {
      let res = await api('/api/triage/run', {
        method: 'POST',
        body: JSON.stringify(payload)
      });

      const renderRunResult = (r) => {
        const trace = Array.isArray(r.trace) ? r.trace : [];
        document.getElementById('run-result').classList.remove('hidden');
        document.getElementById('run-outcome-value').textContent =
          r.status === 'RUNNING' ? `RUNNING (${trace.length} hops)...` : r.outcome;
        document.getElementById('run-summary').textContent = r.summary || '';
        document.getElementById('run-gremlin').textContent = r.gremlinQuery || '';

        const llmPill = document.getElementById('run-llm-pill');
        llmPill.textContent = r.llmCalls === 0
          ? `${r.mcpCalls} MCP · 0 LLM · ${r.totalElapsedMs}ms (${r.status === 'RUNNING' ? 'Running' : 'Deterministic'})`
          : `${r.mcpCalls} MCP · ${r.llmCalls} LLM · ${r.totalElapsedMs}ms`;
        llmPill.className = `pill ${r.llmCalls === 0 ? 'pill-live' : 'pill-llm'}`;

        document.getElementById('run-trace-list').innerHTML = trace.map(t => `
          <li>
            <span class="badge badge-${escapeHtml(t.kind)}">${escapeHtml(t.kind)}</span>
            <strong>${escapeHtml(t.stepName)}</strong>
            <span class="muted">(${t.elapsedMs}ms)</span>
            <div>Matched: <code>${escapeHtml(t.matchedExpr)}</code></div>
            <div class="muted">${escapeHtml(t.detail)}</div>
          </li>
        `).join('');

        const callout = document.getElementById('run-proposal-callout');
        if (r.proposal) {
          callout.classList.remove('hidden');
          callout.innerHTML = `
            <div><strong>Graph Update Proposed:</strong> ${escapeHtml(r.proposal.summary)}</div>
            <button type="button" class="btn btn-small btn-success" id="btn-jump-proposals">Review &amp; Approve Proposal →</button>
          `;
          document.getElementById('btn-jump-proposals').addEventListener('click', () => switchTab('proposals'));
        } else if (r.status === 'COMPLETED' && r.llmCalls > 0) {
          callout.classList.remove('hidden');
          callout.innerHTML = `
            <div>This break fell through to the <strong>LLM</strong> node. Want the Playbook Evolution agent to propose a deterministic <code>MCP_TOOL</code> rule?</div>
            <button type="button" class="btn btn-small btn-primary" id="btn-generate-proposal">✨ Propose Graph Update from This Run</button>
          `;
          document.getElementById('btn-generate-proposal').addEventListener('click', async ev => {
            await triggerProposalGeneration(r.runId, ev.target);
          });
        } else {
          callout.classList.add('hidden');
        }

        setActiveRunTrace(r);
      };

      renderRunResult(res);

      while (res.status === 'RUNNING') {
        await new Promise(resolve => setTimeout(resolve, 350));
        res = await api(`/api/triage/runs/${encodeURIComponent(res.runId)}`);
        renderRunResult(res);
      }

      await refreshAll();
    } catch (err) {
      alert('Triage execution failed: ' + err.message);
    } finally {
      stopProgressPolling();
      submitBtn.disabled = false;
      submitBtn.textContent = 'Execute Through Triage Graph';
    }
  });

  document.getElementById('toggle-domain').addEventListener('change', async e => {
    state.includeDomain = e.target.checked;
    await refreshAll();
  });

  document.getElementById('btn-reset').addEventListener('click', async () => {
    if (!confirm('Reset triage graph back to v1 seed?')) return;
    await api('/api/graph/reset', { method: 'POST' });
    state.traceNodeIds.clear();
    state.traceEdgePairs.clear();
    document.getElementById('run-result').classList.add('hidden');
    await refreshAll();
  });

  document.getElementById('btn-clear-highlight').addEventListener('click', () => {
    state.activeRun = null;
    state.traceByStepId.clear();
    state.traceNodeIds.clear();
    state.traceEdgePairs.clear();
    renderMermaidGraph();
  });

  async function triggerProposalGeneration(runId, btn) {
    const prevText = btn ? btn.textContent : '';
    if (btn) {
      btn.disabled = true;
      btn.textContent = 'Generating proposal...';
    }
    startProgressPolling(`Analyzing run ${runId} to propose a deterministic graph update...`);
    try {
      await api(`/api/proposals/generate/${encodeURIComponent(runId)}`, { method: 'POST' });
      await refreshAll();
      switchTab('proposals');
    } catch (err) {
      alert('Proposal generation failed: ' + err.message);
    } finally {
      stopProgressPolling();
      if (btn) {
        btn.disabled = false;
        btn.textContent = prevText;
      }
    }
  }

  function escapeHtml(str) {
    return str.replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  }

  refreshAll();
})();
