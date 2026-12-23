'use strict';

/* ==========================================================================
   景区刷脸通行 · 原型 v0.1 — 演示控制台脚本
   - 纯静态、同源 fetch('/api/...')。
   - 所有服务端字符串只经 textContent / DOM API 写入，不使用 innerHTML。
   ========================================================================== */

const TABS = ['enroll', 'verify', 'admin'];
const $id = (id) => document.getElementById(id);

const MODE_ORDER = ['ONE_TO_ONE', 'ONE_TO_N', 'AUTO'];
const MODE_META = {
  ONE_TO_ONE: {
    short: '1:1',
    name: '1:1 比对',
    desc: '凭票码取模板，仅与票码绑定的建档做一对一比对。',
    tag: '需要票码',
  },
  ONE_TO_N: {
    short: '1:N',
    name: '1:N 票池检索',
    desc: '在有效票池内检索最相似的人脸，票码不参与比对。',
    tag: '无需票码',
  },
  AUTO: {
    short: 'AUTO',
    name: '自动分流',
    desc: '有票码走 1:1，无票码走 1:N。',
    tag: '按票码自动选',
  },
};

const DECISION_META = {
  PASS: { tone: 'pass', glyph: '✓', label: 'PASS', zh: '通过 · 请通行', shortZh: '通过' },
  REJECT: { tone: 'reject', glyph: '×', label: 'REJECT', zh: '拒绝 · 不开闸', shortZh: '拒绝' },
  MANUAL_REVIEW: { tone: 'review', glyph: '!', label: 'MANUAL_REVIEW', zh: '转人工复核 · 不开闸', shortZh: '转人工' },
};

const REASON_ZH = {
  MATCH: '匹配成功',
  REVIEW_BAND: '处于复核区间',
  MARGIN_TOO_SMALL: '领先间隔不足',
  NO_MATCH: '未匹配',
  QUALITY_REJECTED: '照片质量未通过',
  TICKET_REQUIRED: '缺少票码',
  TICKET_NOT_ENROLLED: '票码未建档或已撤销',
  TICKET_NOT_YET_VALID: '票码尚未生效',
  TICKET_EXPIRED: '票码已过期',
  TICKET_EXHAUSTED: '票码可用次数已用尽',
};

const STAGE_ZH = { ENROLLMENT: '建档策略', CAPTURE: '抓拍策略' };

const METRIC_DEFS = [
  { key: 'imageWidth', label: '图片宽度', digits: 0, unit: 'px' },
  { key: 'imageHeight', label: '图片高度', digits: 0, unit: 'px' },
  { key: 'faceCount', label: '人脸数量', digits: 0, unit: '' },
  { key: 'faceConfidence', label: '人脸置信度', digits: 2, unit: '' },
  { key: 'faceWidthPx', label: '人脸宽度', digits: 0, unit: 'px' },
  { key: 'faceWidthRatio', label: '人脸宽度占比', digits: 1, percent: true, unit: '' },
  { key: 'brightnessMean', label: '平均亮度', digits: 1, unit: '' },
  { key: 'contrastStd', label: '对比度', digits: 1, unit: '' },
  { key: 'sharpnessLaplacianVar', label: '清晰度', digits: 1, unit: '' },
];

const THRESHOLD_DEFS = [
  { key: 'oneToOneAccept', label: '1:1 接受阈值', desc: '1:1：score ≥ 该值 → PASS' },
  { key: 'oneToOneReview', label: '1:1 复核阈值', desc: '1:1：复核阈值 ≤ score < 接受阈值 → MANUAL_REVIEW' },
  { key: 'oneToNAccept', label: '1:N 接受阈值', desc: '1:N：best ≥ 该值，且领先间隔达标 → PASS' },
  { key: 'oneToNReview', label: '1:N 复核阈值', desc: '1:N：best 低于接受阈值但 ≥ 该值 → MANUAL_REVIEW' },
  { key: 'oneToNMargin', label: '1:N 领先间隔', desc: '1:N：best − second ≥ 该值，才可直接 PASS' },
];

const FILE_UI = {
  enroll: {
    input: 'enrollFile', zone: 'enrollDropzone', image: 'enrollPreview',
    name: 'enrollFileName', size: 'enrollFileSize',
  },
  verify: {
    input: 'verifyFile', zone: 'verifyDropzone', image: 'verifyPreview',
    name: 'verifyFileName', size: 'verifyFileSize',
  },
};

const state = {
  activeTab: 'enroll',
  health: { status: 'loading', data: null, error: null },
  config: { status: 'loading', data: null, error: null, saving: false, notice: null },
  enrollments: { status: 'loading', items: [], error: null, updatedAt: null },
  verifications: { status: 'loading', items: [], error: null, updatedAt: null },
  audit: { status: 'loading', items: [], error: null, updatedAt: null },
  enrollResult: { status: 'idle', data: null, error: null },
  verifyResult: { status: 'idle', data: null, error: null },
  enrollBusy: false,
  verifyBusy: false,
  revoking: false,
  pendingRevoke: null,
  files: { enroll: null, verify: null },
};

const files = state.files;
const seq = { health: 0, config: 0, enrollments: 0, verifications: 0, audit: 0 };

/* ------------------------------ Small utilities ------------------------------ */

function pad2(n) { return String(n).padStart(2, '0'); }

function parseDate(value) {
  if (value === null || value === undefined || value === '') return null;
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}

function formatDateTime(value, opts = {}) {
  const d = parseDate(value);
  if (!d) return '—';
  const datePart = `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
  const clock = `${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`;
  if (opts.timeOnly) return clock;
  if (opts.dateOnly) return datePart;
  if (opts.minutePrecision) return `${datePart} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  return `${datePart} ${clock}`;
}

function toFiniteNumber(value) {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const n = Number(value);
    return Number.isFinite(n) ? n : null;
  }
  return null;
}

function fixed(value, digits) {
  const n = toFiniteNumber(value);
  return n === null ? '—' : n.toFixed(digits);
}

function formatThreshold(value) { return fixed(value, 3); }

function formatBytes(bytes) {
  const n = toFiniteNumber(bytes);
  if (n === null) return '—';
  if (n < 1024) return `${Math.round(n)} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(1)} MB`;
}

function decisionInfo(decision) {
  if (Object.prototype.hasOwnProperty.call(DECISION_META, decision)) return DECISION_META[decision];
  return { tone: 'neutral', glyph: '?', label: decision || 'UNKNOWN', zh: '未知决定', shortZh: '未知' };
}

function modeInfo(mode) {
  if (Object.prototype.hasOwnProperty.call(MODE_META, mode)) return MODE_META[mode];
  return { short: mode || '—', name: mode || '未知模式', desc: '', tag: '' };
}

function stageLabel(stage) {
  if (!stage) return '—';
  return STAGE_ZH[stage] ? `${stage} · ${STAGE_ZH[stage]}` : String(stage);
}

function reasonZh(code) {
  return Object.prototype.hasOwnProperty.call(REASON_ZH, code) ? REASON_ZH[code] : '';
}

function emptyState(title, detail, opts = {}) {
  const children = [];
  if (opts.glyph) {
    children.push(el('span', { class: 'empty-icon is-glyph', 'aria-hidden': 'true' }, opts.glyph));
  }
  children.push(el('strong', { class: 'empty-title' }, title));
  if (detail) children.push(el('p', {}, detail));
  if (opts.actionLabel && opts.action) {
    children.push(el('button', {
      class: 'btn btn-secondary btn-compact', type: 'button', dataset: { action: opts.action },
    }, opts.actionLabel));
  }
  return el('div', { class: `empty-state${opts.compact ? ' compact' : ''}` }, ...children);
}

/* ------------------------------ DOM builder ------------------------------ */

function appendChildren(parent, children) {
  for (const child of children) {
    if (child === null || child === undefined || child === false) continue;
    if (Array.isArray(child)) appendChildren(parent, child);
    else if (child instanceof Node) parent.appendChild(child);
    else parent.appendChild(document.createTextNode(String(child)));
  }
}

/**
 * Tiny hyperscript helper. Server data must only be passed as text/child nodes or
 * attribute values that are later read as text, never concatenated into HTML.
 */
function el(tag, props, ...children) {
  const node = document.createElement(tag);
  if (props) {
    for (const [key, value] of Object.entries(props)) {
      if (value === null || value === undefined || value === false) continue;
      if (key === 'class') node.className = value;
      else if (key === 'text') node.textContent = value;
      else if (key === 'dataset') {
        for (const [dataKey, dataValue] of Object.entries(value)) {
          if (dataValue !== null && dataValue !== undefined) node.dataset[dataKey] = String(dataValue);
        }
      } else if (key === 'on') {
        for (const [eventName, handler] of Object.entries(value)) node.addEventListener(eventName, handler);
      } else if (key === 'attrs') {
        for (const [attrName, attrValue] of Object.entries(value)) {
          if (attrValue !== null && attrValue !== undefined && attrValue !== false) node.setAttribute(attrName, String(attrValue));
        }
      } else if (key in node) {
        try { node[key] = value; } catch { node.setAttribute(key, String(value)); }
      } else {
        node.setAttribute(key, String(value));
      }
    }
  }
  appendChildren(node, children);
  return node;
}

/* ------------------------------ Toasts ------------------------------ */

function showToast(message, tone = 'info', options = {}) {
  const region = $id('toastRegion');
  if (!region) return;
  while (region.children.length >= 3) region.firstElementChild.remove();
  const markMap = { success: '✓', error: '!', warning: '!', info: 'i' };
  const toast = el('div', { class: `toast toast-${tone}` },
    el('span', { class: 'toast-mark', 'aria-hidden': 'true' }, markMap[tone] || 'i'),
    el('span', { class: 'toast-text' }, String(message || '操作完成'))
  );
  let dismissed = false;
  let timer = null;
  const dismiss = () => {
    if (dismissed) return;
    dismissed = true;
    if (timer) clearTimeout(timer);
    toast.classList.add('is-leaving');
    setTimeout(() => toast.remove(), 220);
  };
  const close = el('button', { class: 'toast-close', type: 'button', 'aria-label': '关闭提示' }, '×');
  close.addEventListener('click', dismiss);
  toast.appendChild(close);
  region.appendChild(toast);
  timer = setTimeout(dismiss, options.duration ?? (tone === 'error' ? 7000 : 4200));
}

/* ------------------------------ Loading / error blocks ------------------------------ */

function buildLoadingBlock(message) {
  return el('div', { class: 'state-block state-block-compact' },
    el('span', { class: 'spinner', 'aria-hidden': 'true' }),
    el('span', {}, message || '正在加载…')
  );
}

function buildLoadingState(title, detail) {
  return el('div', { class: 'state-block' },
    el('span', { class: 'spinner spinner-sm', 'aria-hidden': 'true' }),
    el('div', { class: 'state-content' },
      el('strong', {}, title || '正在处理…'),
      detail ? el('p', {}, detail) : null
    )
  );
}

function buildRetryButton(action, label) {
  const idleLabel = label || '重试';
  const button = el('button', {
    class: 'btn btn-secondary btn-compact', type: 'button',
    dataset: { action, idleLabel, busyLabel: '处理中…' },
  }, el('span', { class: 'btn-spinner', 'aria-hidden': 'true' }), el('span', { class: 'btn-label' }, idleLabel));
  return button;
}

function buildErrorState(title, error, opts = {}) {
  const message = error && error.message ? error.message : '未知错误';
  const code = error && error.code ? String(error.code) : null;
  return el('div', { class: `state-block${opts.compact ? ' state-block-compact' : ''} state-error`, role: 'alert' },
    el('span', { class: 'state-icon', 'aria-hidden': 'true' }, '!'),
    el('div', { class: 'state-content' },
      el('strong', {}, title || '请求失败'),
      el('p', {}, message),
      code ? el('code', { class: 'error-code' }, code) : null,
      opts.retryAction ? buildRetryButton(opts.retryAction, opts.retryLabel || '重试') : null
    )
  );
}

/* ------------------------------ Buttons ------------------------------ */

function setButtonLoading(button, loading, opts = {}) {
  if (!button) return;
  const idleLabel = opts.idleLabel ?? button.dataset.idleLabel ?? button.dataset.idle ?? null;
  const busyLabel = opts.busyLabel ?? button.dataset.busyLabel ?? button.dataset.busy ?? null;
  button.classList.toggle('is-loading', Boolean(loading));
  button.disabled = Boolean(loading);
  button.setAttribute('aria-busy', loading ? 'true' : 'false');
  const label = button.querySelector('.btn-label');
  if (label) {
    if (loading && busyLabel) label.textContent = busyLabel;
    else if (!loading && idleLabel) label.textContent = idleLabel;
  }
}

function syncRefreshButtons() {
  const actions = {
    config: 'refresh-config',
    verifications: 'refresh-verifications',
    enrollments: 'refresh-enrollments',
    audit: 'refresh-audit',
  };
  for (const [key, action] of Object.entries(actions)) {
    const loading = state[key].status === 'loading' || (key === 'config' && state.config.saving);
    document.querySelectorAll(`[data-action="${action}"]`).forEach((button) => {
      setButtonLoading(button, loading);
    });
  }
}


/* ------------------------------ Form feedback & files ------------------------------ */

function showFormAlert(kind, message) {
  const box = $id(kind === 'enroll' ? 'enrollFormAlert' : 'verifyFormAlert');
  const text = $id(kind === 'enroll' ? 'enrollFormAlertText' : 'verifyFormAlertText');
  if (!box || !text) return;
  text.textContent = message || '';
  box.hidden = !message;
}

function clearFormAlert(kind) {
  showFormAlert(kind, '');
}

function clearInvalidMarks(kind) {
  if (kind === 'enroll') {
    ['enrollTicket', 'enrollValidFrom', 'enrollValidTo', 'enrollMaxEntries'].forEach((id) => {
      const input = $id(id); if (input) input.removeAttribute('aria-invalid');
    });
    const consent = $id('enrollConsentBox'); if (consent) consent.classList.remove('is-invalid');
  } else {
    const file = $id('verifyFile'); if (file) file.removeAttribute('aria-invalid');
    const zone = $id('verifyDropzone'); if (zone) zone.classList.remove('is-invalid');
  }
}

function setDropzoneInvalid(kind, invalid) {
  const zone = $id(FILE_UI[kind].zone);
  const input = $id(FILE_UI[kind].input);
  if (zone) zone.classList.toggle('is-invalid', Boolean(invalid));
  if (input) {
    if (invalid) input.setAttribute('aria-invalid', 'true');
    else input.removeAttribute('aria-invalid');
  }
}

function syncFileUi(kind) {
  const ui = FILE_UI[kind];
  const zone = $id(ui.zone);
  if (!zone) return;
  const has = Boolean(files[kind]);
  zone.classList.toggle('has-file', has);
  const empty = zone.querySelector('[data-dropzone-empty]');
  const preview = zone.querySelector('[data-dropzone-preview]');
  if (empty) empty.hidden = has;
  if (preview) preview.hidden = !has;
  if (!has) {
    const img = $id(ui.image);
    if (img) {
      img.removeAttribute('src');
      img.alt = kind === 'enroll' ? '待建档照片预览' : '待核验抓拍照片预览';
    }
    $id(ui.name).textContent = '';
    $id(ui.size).textContent = '';
  }
}

function clearFile(kind) {
  const current = files[kind];
  if (current && current.url) URL.revokeObjectURL(current.url);
  files[kind] = null;
  const input = $id(FILE_UI[kind].input);
  if (input) input.value = '';
  syncFileUi(kind);
}

function acceptFile(kind, file) {
  if (!file) return;
  const input = $id(FILE_UI[kind].input);
  const isImage = file.type ? file.type.startsWith('image/') : /\.(png|jpe?g|webp|gif|bmp)$/i.test(file.name || '');
  if (!isImage) {
    clearFile(kind);
    const message = '请选择图片文件（JPG、PNG 或 WebP）。';
    showFormAlert(kind, message);
    showToast(message, 'error');
    return;
  }
  const previous = files[kind];
  if (previous && previous.url) URL.revokeObjectURL(previous.url);
  let url;
  try { url = URL.createObjectURL(file); } catch { url = ''; }
  files[kind] = { file, url };
  const ui = FILE_UI[kind];
  const img = $id(ui.image);
  if (img && url) img.src = url;
  if (img) img.alt = `${kind === 'enroll' ? '待建档' : '待核验'}照片预览：${file.name || '已选图片'}`;
  $id(ui.name).textContent = file.name || '未命名文件';
  $id(ui.size).textContent = formatBytes(file.size);
  syncFileUi(kind);
  if (input) input.removeAttribute('aria-invalid');
  const zone = $id(ui.zone); if (zone) zone.classList.remove('is-invalid');
  clearFormAlert(kind);
  clearInvalidMarks(kind);
}

function isFieldLocked(kind) {
  const fs = $id(kind === 'enroll' ? 'enrollFields' : 'verifyFields');
  return Boolean(fs && fs.disabled);
}

function setupDropzone(kind) {
  const ui = FILE_UI[kind];
  const zone = $id(ui.zone);
  const input = $id(ui.input);
  if (!zone || !input) return;

  zone.addEventListener('click', (event) => {
    if (event.target.closest('input, button, label, a')) return;
    if (isFieldLocked(kind) || files[kind]) return;
    input.click();
  });

  zone.addEventListener('dragenter', (event) => {
    if (isFieldLocked(kind)) return;
    event.preventDefault();
    zone.classList.add('is-dragging');
  });
  zone.addEventListener('dragover', (event) => {
    event.preventDefault();
    if (event.dataTransfer) event.dataTransfer.dropEffect = isFieldLocked(kind) ? 'none' : 'copy';
    if (!isFieldLocked(kind)) zone.classList.add('is-dragging');
  });
  zone.addEventListener('dragleave', (event) => {
    if (!zone.contains(event.relatedTarget)) zone.classList.remove('is-dragging');
  });
  zone.addEventListener('drop', (event) => {
    event.preventDefault();
    zone.classList.remove('is-dragging');
    if (isFieldLocked(kind)) return;
    const dropped = event.dataTransfer && event.dataTransfer.files ? event.dataTransfer.files[0] : null;
    if (!dropped) return;
    try {
      const dt = new DataTransfer();
      dt.items.add(dropped);
      input.files = dt.files;
    } catch { /* the picked file is still kept in state.files */ }
    acceptFile(kind, dropped);
  });

  input.addEventListener('change', () => {
    const chosen = input.files && input.files[0];
    if (chosen) acceptFile(kind, chosen);
  });
}

function generateTicketCode() {
  const now = new Date();
  const day = `${now.getFullYear()}${pad2(now.getMonth() + 1)}${pad2(now.getDate())}`;
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const values = new Uint32Array(4);
  if (globalThis.crypto && typeof globalThis.crypto.getRandomValues === 'function') {
    globalThis.crypto.getRandomValues(values);
  } else {
    for (let i = 0; i < values.length; i += 1) values[i] = Math.floor(Math.random() * 0xffffffff);
  }
  let suffix = '';
  for (const value of values) suffix += alphabet[value % alphabet.length];
  return `T-${day}-${suffix}`;
}

function handleGenerateTicket() {
  const input = $id('enrollTicket');
  if (!input) return;
  input.value = generateTicketCode();
  clearFormAlert('enroll');
  clearInvalidMarks('enroll');
  input.focus();
}

/* ------------------------------ Route preview ------------------------------ */

function updateRoutePreview() {
  const box = $id('routePreview');
  if (!box) return;
  box.classList.remove('is-warn', 'is-pending');
  const ticketInput = $id('verifyTicketCode');
  const ticket = ticketInput ? ticketInput.value.trim() : '';

  if (state.config.status === 'loading') {
    box.classList.add('is-pending');
    box.replaceChildren('正在读取配置，读取后显示本次预计走向。');
    return;
  }
  if (state.config.status !== 'ready' || !state.config.data) {
    box.classList.add('is-pending');
    box.replaceChildren('配置暂不可用，无法计算预计走向。');
    return;
  }

  const mode = state.config.data.mode;
  if (!Object.prototype.hasOwnProperty.call(MODE_META, mode)) {
    box.classList.add('is-pending');
    box.replaceChildren('当前配置模式无法识别，请重新读取配置。');
    return;
  }

  let strongText = '';
  let detailText = '';
  let warn = false;
  if (mode === 'ONE_TO_ONE') {
    if (ticket) { strongText = '预计 1:1 比对'; detailText = '按票码取模板'; }
    else { warn = true; strongText = '预计被拒绝：缺少票码'; detailText = '1:1 模式下必须先有票码'; }
  } else if (mode === 'ONE_TO_N') {
    strongText = '预计 1:N 票池检索';
    detailText = '票码不参与比对' + (ticket ? '，仅作记录' : '');
  } else if (mode === 'AUTO') {
    if (ticket) { strongText = '预计 1:1 比对'; detailText = 'AUTO + 有票码 → 1:1'; }
    else { strongText = '预计 1:N 票池检索'; detailText = 'AUTO + 无票码 → 1:N'; }
  }
  if (warn) box.classList.add('is-warn');
  box.replaceChildren(
    el('span', { class: 'route-label' }, '预计走向'),
    el('strong', {}, strongText),
    el('span', {}, ' · ' + detailText)
  );
}

/* ------------------------------ Health ------------------------------ */

function renderHealth() {
  const chip = $id('healthChip');
  const text = $id('healthText');
  const alert = $id('serviceAlert');
  const alertMessage = $id('serviceAlertMessage');
  if (!chip || !text) return;
  chip.classList.remove('is-loading', 'is-ready', 'is-error');
  const st = state.health;
  if (st.status === 'loading') {
    chip.classList.add('is-loading');
    chip.disabled = true;
    chip.title = '正在检查本机服务状态';
    text.textContent = '正在连接服务…';
    if (alert) alert.hidden = true;
    return;
  }
  chip.disabled = false;
  if (st.status === 'error') {
    chip.classList.add('is-error');
    chip.title = '点击重试连接服务';
    text.textContent = '服务不可用 · 点击重试';
    if (alert) alert.hidden = false;
    if (alertMessage) alertMessage.textContent = st.error && st.error.message ? st.error.message : '请确认本机后端已启动。';
    return;
  }
  chip.classList.add('is-ready');
  const data = st.data || {};
  const version = data.version ? ` · v${data.version}` : '';
  text.textContent = `服务在线${version}`;
  const details = [data.engine, data.modelVersion].filter(Boolean).join(' · ');
  chip.title = details ? `${details} · 点击刷新服务状态` : '点击刷新服务状态';
  if (alert) alert.hidden = true;
  if (alertMessage) alertMessage.textContent = '';
}

/* ------------------------------ Mode / config rendering ------------------------------ */

function buildActionButton(action, label, busyLabel) {
  return el('button', {
    class: 'btn btn-ghost btn-compact', type: 'button',
    dataset: { action, idleLabel: label, busyLabel: busyLabel || '处理中…' },
  }, el('span', { class: 'btn-spinner', 'aria-hidden': 'true' }), el('span', { class: 'btn-label' }, label));
}

function buildInlineNotice(tone, message) {
  return el('div', { class: `inline-alert config-notice${tone === 'success' ? ' is-success' : ''}`, role: 'status' },
    el('span', { class: 'inline-alert-icon', 'aria-hidden': 'true' }, tone === 'success' ? '✓' : '!'),
    el('span', { class: 'inline-alert-text' }, message)
  );
}

function buildModeOption(mode, checked) {
  const meta = modeInfo(mode);
  const input = el('input', {
    class: 'sr-only', type: 'radio', name: 'mode', value: mode, checked,
  });
  const card = el('span', { class: 'mode-card' },
    el('span', { class: 'mode-card-top' },
      el('span', { class: 'mode-symbol', 'aria-hidden': 'true' }, meta.short),
      el('span', { class: 'mode-check', 'aria-hidden': 'true' })
    ),
    el('span', { class: 'mode-name' }, meta.name, el('small', {}, mode)),
    el('span', { class: 'mode-desc' }, meta.desc),
    el('span', { class: 'mode-tag' }, meta.tag)
  );
  return el('label', { class: 'mode-option', dataset: { mode } }, input, card);
}

function buildModeSnapshot(cfg) {
  const meta = modeInfo(cfg.mode);
  const inner = el('div', { class: 'mode-snapshot-inner', dataset: { mode: cfg.mode || '' } },
    el('span', { class: 'mode-snapshot-symbol', 'aria-hidden': 'true' }, meta.short),
    el('div', { class: 'mode-snapshot-copy' },
      el('span', { class: 'mode-snapshot-kicker' }, '当前后台模式 CURRENT MODE'),
      el('h3', { class: 'mode-snapshot-title' }, meta.name, el('code', {}, cfg.mode || '—')),
      el('p', { class: 'mode-snapshot-desc' }, meta.desc || '当前配置模式')
    ),
    el('div', { class: 'mode-snapshot-side' },
      el('div', { class: 'mode-snapshot-meta' },
        el('strong', {}, `配置版本 v${cfg.version ?? '—'}`),
        el('span', {}, `更新于 ${formatDateTime(cfg.updatedAt)}`)
      ),
      buildActionButton('refresh-config', '重新读取', '读取中…')
    )
  );
  return inner;
}

function clearConfigSaveError(form) {
  const box = form.querySelector('#configSaveAlert');
  if (box) box.hidden = true;
  const text = form.querySelector('#configSaveAlertText');
  if (text) text.textContent = '';
}

function showConfigSaveError(form, message) {
  const box = form.querySelector('#configSaveAlert');
  const text = form.querySelector('#configSaveAlertText');
  if (!box || !text) return;
  text.textContent = message || '保存失败';
  box.hidden = false;
}

function buildConfigForm(cfg) {
  const form = el('form', { class: 'config-form', id: 'configForm', novalidate: true });
  form.appendChild(el('div', { class: 'config-meta' },
    el('span', { class: 'version-badge' }, '配置版本 ', el('strong', {}, `v${cfg.version ?? '—'}`)),
    el('span', { class: 'config-meta-item' }, `更新于 ${formatDateTime(cfg.updatedAt)}`),
    el('span', { class: 'config-meta-item' }, '更新人 ', el('code', {}, cfg.updatedBy || '—'))
  ));

  if (state.config.notice && state.config.notice.message) {
    form.appendChild(buildInlineNotice(state.config.notice.tone, state.config.notice.message));
  }

  const modeFieldset = el('fieldset', { class: 'mode-options', id: 'modeFieldset' },
    el('legend', { class: 'sr-only' }, '选择全局核验模式')
  );
  MODE_ORDER.forEach((mode) => modeFieldset.appendChild(buildModeOption(mode, cfg.mode === mode)));
  form.appendChild(modeFieldset);

  form.appendChild(el('div', { class: 'inline-alert', id: 'configSaveAlert', role: 'alert', hidden: true },
    el('span', { class: 'inline-alert-icon', 'aria-hidden': 'true' }, '!'),
    el('span', { class: 'inline-alert-text', id: 'configSaveAlertText' })
  ));

  const saveButton = el('button', {
    class: 'btn btn-primary', id: 'configSaveBtn', type: 'submit',
    dataset: { idleLabel: '保存模式', busyLabel: '正在保存…' },
  }, el('span', { class: 'btn-spinner', 'aria-hidden': 'true' }), el('span', { class: 'btn-label' }, '保存模式'));

  form.appendChild(el('div', { class: 'config-actions' }, saveButton,
    el('p', { class: 'config-note' }, '保存后配置版本 +1，并写入一条 CONFIG_UPDATED 审计记录。')
  ));

  form.addEventListener('submit', handleConfigSubmit);
  form.addEventListener('change', (event) => {
    if (event.target && event.target.name === 'mode') {
      const notice = form.querySelector('.config-notice');
      if (notice) notice.remove();
      state.config.notice = null;
      clearConfigSaveError(form);
    }
  });
  return form;
}

function buildThresholdList(thresholds) {
  const values = thresholds && typeof thresholds === 'object' ? thresholds : {};
  const list = el('div', { class: 'threshold-list' });
  THRESHOLD_DEFS.forEach((def) => {
    const value = toFiniteNumber(values[def.key]);
    list.appendChild(el('div', { class: 'threshold-item' },
      el('div', { class: 'threshold-main' },
        el('span', { class: 'threshold-label' }, def.label),
        el('code', { class: 'threshold-key' }, def.key)
      ),
      el('strong', { class: 'threshold-value' }, value === null ? '—' : value.toFixed(3)),
      el('span', { class: 'threshold-desc' }, def.desc)
    ));
  });
  return el('div', { class: 'thresholds-panel' },
    el('p', { class: 'threshold-note' }, '初始占位值，未用景区现场数据标定。此处只读展示；实际判定以服务端返回的阈值为准。'),
    list,
    el('p', { class: 'threshold-footnote' }, '1:N 的 margin 是 best − second 的最小领先量；1:1 不使用 marginThreshold。')
  );
}

function renderConfig() {
  const verifyBox = $id('verifyModeSnapshot');
  const adminBox = $id('adminConfigArea');
  const thresholdBox = $id('adminThresholdArea');
  const st = state.config;

  if (st.status === 'loading') {
    if (verifyBox) {
      verifyBox.replaceChildren(el('div', { class: 'state-inline' },
        el('span', { class: 'spinner spinner-sm', 'aria-hidden': 'true' }),
        el('span', {}, '正在读取后台当前模式…')
      ));
    }
    if (adminBox) adminBox.replaceChildren(buildLoadingBlock('正在读取配置…'));
    if (thresholdBox) thresholdBox.replaceChildren(buildLoadingBlock('正在读取阈值…'));
    updateRoutePreview();
    syncRefreshButtons();
    return;
  }

  if (st.status === 'error') {
    const err = st.error || new Error('配置读取失败');
    if (verifyBox) {
      verifyBox.replaceChildren(buildErrorState('无法读取当前模式', err, {
        compact: true, retryAction: 'refresh-config', retryLabel: '重新读取',
      }));
    }
    if (adminBox) {
      adminBox.replaceChildren(buildErrorState('配置读取失败', err, {
        retryAction: 'refresh-config', retryLabel: '重试',
      }));
    }
    if (thresholdBox) {
      thresholdBox.replaceChildren(el('div', { class: 'state-block state-block-compact' },
        el('span', { class: 'state-icon', 'aria-hidden': 'true' }, '—'),
        el('span', {}, '配置读取失败，阈值暂不可用。')
      ));
    }
    updateRoutePreview();
    syncRefreshButtons();
    return;
  }

  const cfg = st.data || {};
  if (verifyBox) verifyBox.replaceChildren(buildModeSnapshot(cfg));
  if (adminBox) adminBox.replaceChildren(buildConfigForm(cfg));
  if (thresholdBox) thresholdBox.replaceChildren(buildThresholdList(cfg.thresholds));
  updateRoutePreview();
  syncRefreshButtons();
}

/* ------------------------------ Quality panel / results ------------------------------ */

function formatMetricValue(def, raw) {
  const n = toFiniteNumber(raw);
  if (n === null) return '—';
  if (def.percent) return `${(n * 100).toFixed(def.digits ?? 1)}%`;
  const value = n.toFixed(def.digits ?? 1);
  return def.unit ? `${value} ${def.unit}` : value;
}

function timeNode(value, opts = {}) {
  const node = el('time', { dateTime: value || null, title: value ? String(value) : null }, formatDateTime(value, opts));
  return node;
}

function nullValue() {
  return el('span', { class: 'null-value', title: 'null' }, '—');
}

function kvItem(labelText, codeKey, valueNode, opts = {}) {
  return el('div', { class: `kv-item${opts.wide ? ' is-wide' : ''}` },
    el('dt', {}, labelText, codeKey ? el('code', {}, codeKey) : null),
    el('dd', {}, valueNode)
  );
}

function buildQualityPanel(quality, kickerText) {
  const title = kickerText || '质量门禁报告';
  if (!quality || typeof quality !== 'object') {
    return el('section', { class: 'quality-panel', 'aria-label': title },
      el('p', { class: 'quality-meta' }, '本次响应未包含质量报告。')
    );
  }

  const passed = quality.passed === true;
  const tone = passed ? 'pass' : 'reject';
  const score = toFiniteNumber(quality.score);
  const clampedScore = score === null ? 0 : Math.max(0, Math.min(100, score));
  const ofiq = quality.ofiq && typeof quality.ofiq === 'object' ? quality.ofiq : null;
  const ofiqMode = Boolean(ofiq) || String(quality.policyVersion || '').toLowerCase().startsWith('ofiq');
  const panel = el('section', { class: `quality-panel tone-${tone}`, 'aria-label': title });

  panel.appendChild(el('div', { class: 'quality-head' },
    el('div', {},
      el('span', { class: 'quality-kicker' }, title),
      el('div', { class: 'quality-state' },
        el('span', { class: 'quality-state-icon', 'aria-hidden': 'true' }, passed ? '✓' : '!'),
        el('strong', {}, passed ? '通过' : '不通过'),
        el('span', { class: 'quality-stage-tag' }, stageLabel(quality.stage))
      )
    ),
    el('div', { class: 'quality-score' },
      el('span', { class: 'quality-score-label' }, ofiqMode ? 'OFIQ 统一质量分' : '启发式质量分'),
      el('div', { class: 'quality-score-value' },
        el('strong', {}, score === null ? '—' : score.toFixed(1)),
        el('span', {}, '/ 100')
      )
    )
  ));

  const bar = el('div', { class: 'quality-bar', 'aria-hidden': 'true' }, el('span', {}));
  bar.firstElementChild.style.width = `${clampedScore}%`;
  panel.appendChild(bar);
  panel.appendChild(el('p', { class: 'quality-meta' },
    '策略 ', el('code', {}, quality.stage || '—'),
    ' · 策略版本 ', el('code', {}, quality.policyVersion || '—'),
    ofiqMode ? ' · OFIQ 统一质量分（0–100，越高越好）' : ' · 质量分是启发式展示分，不是 OFIQ 分'
  ));

  const issues = Array.isArray(quality.issues) ? quality.issues : [];
  if (issues.length > 0) {
    const list = el('ul', { class: 'issue-list' });
    issues.forEach((issue) => {
      let code = 'UNKNOWN';
      let message = '';
      if (issue && typeof issue === 'object') {
        code = issue.code ? String(issue.code) : 'UNKNOWN';
        message = issue.message ? String(issue.message) : '';
      } else if (issue !== null && issue !== undefined) {
        code = String(issue);
      }
      list.appendChild(el('li', { class: 'issue-item' },
        el('code', {}, code), message ? el('span', {}, message) : null
      ));
    });
    panel.appendChild(el('div', { class: 'issue-block' },
      el('h4', {}, '质量问题 ', el('span', { class: 'count-badge' }, `${issues.length} 项`)),
      list
    ));
  } else {
    panel.appendChild(el('p', { class: 'issue-empty' },
      el('span', { class: 'check-glyph', 'aria-hidden': 'true' }, '✓'),
      '未发现质量问题'
    ));
  }

  const metrics = quality.metrics && typeof quality.metrics === 'object' ? quality.metrics : {};
  const grid = el('div', { class: 'metric-grid' });
  METRIC_DEFS.forEach((def) => {
    const raw = metrics[def.key];
    const numeric = toFiniteNumber(raw);
    grid.appendChild(el('div', { class: 'metric-item' },
      el('span', { class: 'metric-label' }, def.label, el('code', {}, def.key)),
      el('strong', { class: `metric-value${numeric === null ? ' is-null' : ''}` }, formatMetricValue(def, raw))
    ));
  });
  panel.appendChild(el('div', { class: 'metrics-block' },
    el('h4', { class: 'metrics-title' }, '质量指标 ', el('code', {}, 'metrics')),
    grid
  ));

  if (ofiq) {
    const comps = ofiq.componentScores && typeof ofiq.componentScores === 'object' ? ofiq.componentScores : {};
    const wanted = ['UnifiedQualityScore', 'SingleFacePresent', 'InterEyeDistance', 'EyesVisible', 'FaceOcclusionPrevention'];
    const ogrid = el('div', { class: 'metric-grid' });
    wanted.forEach((key) => {
      if (Object.prototype.hasOwnProperty.call(comps, key)) {
        ogrid.appendChild(el('div', { class: 'metric-item' },
          el('span', { class: 'metric-label' }, key, el('code', {}, 'OFIQ scalar')),
          el('strong', { class: 'metric-value' }, fixed(comps[key], 0))
        ));
      }
    });
    panel.appendChild(el('div', { class: 'metrics-block' },
      el('h4', { class: 'metrics-title' }, 'OFIQ 分项 ', el('code', {}, ofiq.libraryVersion || ofiq.version || 'ofiq')),
      ogrid
    ));
  }

  return panel;
}

function buildEnrollReady(data) {
  const rec = data && typeof data === 'object' ? data : {};
  const accepted = rec.accepted === true;
  const tone = accepted ? 'pass' : 'reject';
  const stack = el('div', { class: 'result-stack' });

  stack.appendChild(el('div', { class: `receipt-verdict tone-${tone}` },
    el('div', { class: 'receipt-mark', 'aria-hidden': 'true' }, accepted ? '✓' : '!'),
    el('div', { class: 'receipt-copy' },
      el('span', { class: 'receipt-kicker' }, '建档回执 · accepted'),
      el('h4', { class: 'receipt-title' }, accepted ? '已建档' : '未建档'),
      el('p', { class: 'receipt-message' },
        rec.message || (accepted ? '照片质量符合要求，已建档' : '未通过质量门禁，本次未建档')
      )
    )
  ));

  if (accepted) {
    const ticket = rec.ticketCode === null || rec.ticketCode === undefined ? '' : String(rec.ticketCode);
    stack.appendChild(el('div', { class: 'next-step' },
      el('div', { class: 'next-step-copy' },
        el('span', { class: 'next-step-title' }, '下一步'),
        el('p', { class: 'next-step-text' }, '照片已通过质量门禁并建档。可以带票码去闸机核验，选择一张抓拍照片即可。')
      ),
      el('button', {
        class: 'btn btn-primary btn-compact', type: 'button',
        dataset: { action: 'goto-verify', ticket },
      }, '前往闸机核验 ', el('span', { 'aria-hidden': 'true' }, '→'))
    ));
  }

  const kv = el('dl', { class: 'kv-grid' });
  kv.appendChild(kvItem('建档结果', 'accepted',
    el('code', { class: `code-chip${accepted ? '' : ' is-reject'}` }, String(accepted))));
  kv.appendChild(kvItem('建档 ID', 'enrollmentId',
    rec.enrollmentId ? el('code', { class: 'code-chip' }, String(rec.enrollmentId)) : nullValue()));
  kv.appendChild(kvItem('票码', 'ticketCode',
    rec.ticketCode ? el('span', { class: 'ticket-code' }, String(rec.ticketCode)) : nullValue()));
  kv.appendChild(kvItem('已用 / 上限', 'entriesUsed / maxEntries',
    `${fixed(rec.entriesUsed, 0)} / ${fixed(rec.maxEntries, 0)}`));
  kv.appendChild(kvItem('有效期', 'validFrom → validTo',
    el('span', { class: 'kv-validity' },
      timeNode(rec.validFrom, { minutePrecision: true }),
      el('span', { class: 'kv-arrow', 'aria-hidden': 'true' }, '→'),
      timeNode(rec.validTo, { minutePrecision: true })
    ), { wide: true }));
  stack.appendChild(kv);

  stack.appendChild(buildQualityPanel(rec.quality, '质量门禁报告'));
  stack.appendChild(el('p', { class: 'response-footnote' },
    'createdAt ', el('code', {}, rec.createdAt || '—'),
    ' · modelVersion ', el('code', {}, rec.modelVersion || '—')
  ));
  return stack;
}

function heroChip(labelText, value) {
  const text = value === null || value === undefined || value === '' ? '—' : String(value);
  return el('span', { class: 'hero-chip' },
    el('span', { class: 'chip-label' }, labelText),
    el('code', {}, text)
  );
}

function thresholdBox(labelText, codeText, value) {
  return el('div', { class: `threshold-box${value === null ? ' is-empty' : ''}` },
    el('span', { class: 't-label' }, labelText),
    el('strong', {}, value === null ? '—' : value.toFixed(3)),
    el('code', { class: 't-code' }, codeText)
  );
}

function buildVerifyDecision(data) {
  const rec = data && typeof data === 'object' ? data : {};
  const info = decisionInfo(rec.decision);
  const result = el('article', { class: `decision-result tone-${info.tone}` });

  const createdAt = rec.createdAt || null;
  const effectiveText = rec.effectiveMode ? `${modeInfo(rec.effectiveMode).short} · ${rec.effectiveMode}` : '—';
  const latency = toFiniteNumber(rec.latencyMs);
  const hero = el('div', { class: 'decision-hero' },
    el('div', { class: 'decision-hero-top' },
      el('span', { class: 'decision-kicker' }, '闸机核验决定'),
      el('time', { class: 'decision-hero-time', dateTime: createdAt, title: createdAt }, formatDateTime(createdAt))
    ),
    el('div', { class: 'decision-hero-main' },
      el('div', { class: 'decision-badge', 'aria-hidden': 'true' }, info.glyph),
      el('div', { class: 'decision-hero-copy' },
        el('strong', { class: 'decision-code' }, info.label),
        el('span', { class: 'decision-zh' }, info.zh),
        el('p', { class: 'decision-message' }, rec.message || info.zh)
      )
    ),
    el('div', { class: 'decision-hero-foot' },
      heroChip('reasonCode', rec.reasonCode),
      heroChip('effectiveMode', effectiveText),
      heroChip('latencyMs', latency === null ? null : `${latency} ms`)
    )
  );

  const score = toFiniteNumber(rec.score);
  const second = toFiniteNumber(rec.secondScore);
  const accept = toFiniteNumber(rec.acceptThreshold);
  const review = toFiniteNumber(rec.reviewThreshold);
  const margin = toFiniteNumber(rec.marginThreshold);

  const scoreMain = el('div', { class: 'score-main' },
    el('span', { class: 'stat-label' }, 'score ', el('code', {}, '余弦相似度 -1…1')),
    el('strong', { class: `score-big${score === null ? ' is-empty' : ''}` }, score === null ? '—' : score.toFixed(3)),
    el('p', { class: 'score-sub' }, score === null ? '未进入比对' : '越大越像')
  );
  const thresholdGrid = el('div', { class: 'threshold-grid' },
    thresholdBox('接受阈值', 'acceptThreshold', accept),
    thresholdBox('复核阈值', 'reviewThreshold', review),
    thresholdBox('领先间隔', 'marginThreshold', margin)
  );

  const kv = el('dl', { class: 'kv-grid' });
  kv.appendChild(kvItem('候选建档', 'candidateEnrollmentId',
    rec.candidateEnrollmentId ? el('code', { class: 'code-chip' }, String(rec.candidateEnrollmentId)) : nullValue(),
    { wide: true }));
  kv.appendChild(kvItem('票码', 'ticketCode',
    rec.ticketCode ? el('code', { class: 'code-chip' }, String(rec.ticketCode)) : nullValue()));
  kv.appendChild(kvItem('闸机', 'gateId', rec.gateId ? String(rec.gateId) : '—'));
  kv.appendChild(kvItem('配置模式', 'configuredMode', rec.configuredMode ? `${modeInfo(rec.configuredMode).name} · ${rec.configuredMode}` : '—'));
  kv.appendChild(kvItem('次选分数', 'secondScore', second === null ? nullValue() : second.toFixed(3)));
  kv.appendChild(kvItem('活体检测', 'livenessChecked', rec.livenessChecked === true ? 'true · 已接入' : 'false · 未接入'));

  const details = el('section', { class: 'result-section' },
    el('div', { class: 'result-section-title' },
      el('h4', {}, '比对详情'),
      el('span', { class: 'result-section-note' }, rec.decision === 'PASS' ? '仅 PASS 可通行' : '不开闸 · 请人工处理')
    ),
    el('div', { class: 'score-panel' }, scoreMain, thresholdGrid),
    el('div', { class: 'decision-details' }, kv),
    el('p', { class: 'decision-record-foot' }, 'recordId ', el('code', {}, rec.recordId || '—'))
  );

  const body = el('div', { class: 'decision-body' },
    details,
    buildQualityPanel(rec.quality, '抓拍质量报告')
  );
  result.appendChild(hero);
  result.appendChild(body);
  return result;
}

/* ------------------------------ Table / list renderers ------------------------------ */

function buildDecisionPill(decision) {
  const info = decisionInfo(decision);
  return el('span', { class: `decision-pill tone-${info.tone}` },
    el('span', { class: 'pill-code' }, info.label),
    el('span', { class: 'pill-zh' }, info.shortZh)
  );
}

function buildRecordTime(createdAt) {
  if (!parseDate(createdAt)) return el('div', { class: 'cell-main' }, '—');
  return el('div', { class: 'cell-main' },
    el('time', { class: 'record-time', dateTime: createdAt, title: createdAt },
      el('span', { class: 'record-date' }, formatDateTime(createdAt, { dateOnly: true })),
      el('span', { class: 'record-clock' }, formatDateTime(createdAt, { timeOnly: true }))
    )
  );
}

function buildVerificationTable(items) {
  const fragment = document.createDocumentFragment();
  const table = el('table', { class: 'data-table responsive-table records-table' },
    el('caption', { class: 'sr-only' }, '最近 10 条闸机核验记录，最新在前'),
    el('thead', {}, el('tr', {},
      ['时间', '决定', '原因', '模式', '分数'].map((label) => el('th', { scope: 'col' }, label))
    ))
  );
  const tbody = el('tbody');
  items.forEach((item) => {
    const rec = item && typeof item === 'object' ? item : {};
    const reasonCode = rec.reasonCode ? String(rec.reasonCode) : '—';
    const zh = reasonZh(reasonCode);
    const mode = rec.effectiveMode ? String(rec.effectiveMode) : '';
    const score = toFiniteNumber(rec.score);
    const row = el('tr', { dataset: { decision: rec.decision ? String(rec.decision) : '' } },
      el('td', { dataset: { label: '时间' } }, buildRecordTime(rec.createdAt)),
      el('td', { dataset: { label: '决定' } }, buildDecisionPill(rec.decision)),
      el('td', { dataset: { label: '原因' } },
        el('div', { class: 'cell-main reason-cell' },
          el('code', {}, reasonCode),
          zh ? el('span', { class: 'reason-zh' }, zh) : null
        )
      ),
      el('td', { dataset: { label: '模式' } },
        el('div', { class: 'cell-main mode-cell' },
          el('span', { class: 'mode-short' }, mode ? modeInfo(mode).short : '—'),
          el('code', {}, mode || '—')
        )
      ),
      el('td', { dataset: { label: '分数' } },
        el('span', {
          class: `score-cell${score === null ? ' is-null' : ''}`,
          title: score === null ? '未进入比对（null）' : 'SFace 余弦相似度',
        }, score === null ? '—' : score.toFixed(3))
      )
    );
    tbody.appendChild(row);
  });
  table.appendChild(tbody);
  fragment.appendChild(el('div', { class: 'table-wrap' }, table));
  fragment.appendChild(el('div', { class: 'table-footnote' },
    el('span', {}, '最新在前 · 分数为 SFace 余弦相似度，范围 -1…1，越大越像；— 表示未进入比对。'),
    el('span', {}, '显示最近 10 条')
  ));
  return fragment;
}

function deriveAvailability(item, now = Date.now()) {
  if (!item || item.status !== 'ACTIVE') {
    if (item && item.status === 'REVOKED') return { label: '已撤销', tone: 'muted' };
    return null;
  }
  const from = parseDate(item.validFrom);
  const to = parseDate(item.validTo);
  if (from && now < from.getTime()) return { label: '未生效', tone: 'review' };
  if (to && now > to.getTime()) return { label: '已过期', tone: 'muted' };
  const used = toFiniteNumber(item.entriesUsed);
  const max = toFiniteNumber(item.maxEntries);
  if (used !== null && max !== null && used >= max) return { label: '已用尽', tone: 'muted' };
  if (from && to && now >= from.getTime() && now <= to.getTime()) return { label: '在有效票池', tone: 'pass' };
  return { label: 'ACTIVE', tone: 'muted' };
}

function buildEnrollmentTable(items) {
  const fragment = document.createDocumentFragment();
  const table = el('table', { class: 'data-table responsive-table enrollments-table' },
    el('caption', { class: 'sr-only' }, '全部人脸建档列表，包括已撤销的记录'),
    el('thead', {}, el('tr', {},
      ['票码', '建档 ID', '状态', '有效期', '已用 / 上限', '操作'].map((label) => el('th', { scope: 'col' }, label))
    ))
  );
  const tbody = el('tbody');
  items.forEach((item) => {
    const rec = item && typeof item === 'object' ? item : {};
    const status = rec.status ? String(rec.status) : '';
    const id = rec.enrollmentId ? String(rec.enrollmentId) : '';
    const ticket = rec.ticketCode === null || rec.ticketCode === undefined ? '' : String(rec.ticketCode);
    const statusClass = status === 'ACTIVE' ? 'status-active' : status === 'REVOKED' ? 'status-revoked' : '';
    const availability = deriveAvailability(rec);
    const statusNode = el('div', { class: 'status-stack' },
      el('span', { class: `status-pill ${statusClass}` }, status || '—'),
      availability ? el('span', { class: `avail-note avail-${availability.tone}` }, availability.label) : null
    );

    const validity = el('div', { class: 'validity' },
      el('span', {}, el('b', {}, '起'), timeNode(rec.validFrom, { minutePrecision: true })),
      el('span', {}, el('b', {}, '止'), timeNode(rec.validTo, { minutePrecision: true }))
    );

    const used = toFiniteNumber(rec.entriesUsed);
    const max = toFiniteNumber(rec.maxEntries);
    const isFull = used !== null && max !== null && max > 0 && used >= max;
    const usage = el('div', { class: 'usage' },
      el('span', { class: 'usage-text' },
        el('span', { class: isFull ? 'used-full' : '' }, used === null ? '—' : String(used)),
        ' / ', max === null ? '—' : String(max)
      )
    );
    if (used !== null && max !== null) {
      const track = el('span', { class: 'usage-track', 'aria-hidden': 'true' },
        el('span', { class: isFull ? 'is-full' : '' })
      );
      const ratio = max > 0 ? Math.max(0, Math.min(1, used / max)) : 0;
      track.firstElementChild.style.width = `${Math.round(ratio * 100)}%`;
      usage.appendChild(track);
    }

    let actionNode;
    if (status === 'ACTIVE') {
      actionNode = el('button', {
        class: 'btn btn-ghost btn-compact btn-revoke', type: 'button',
        dataset: { action: 'revoke-enrollment', enrollmentId: id, ticketCode: ticket },
        title: '撤销后该票码退出有效票池',
      }, '撤销');
    } else {
      actionNode = el('span', { class: 'revoked-note' }, status === 'REVOKED' ? '已撤销' : '—');
    }

    tbody.appendChild(el('tr', {},
      el('td', { dataset: { label: '票码' } }, el('span', { class: 'ticket-code' }, ticket || '—')),
      el('td', { dataset: { label: '建档 ID' } }, el('span', { class: 'enrollment-id' }, id || '—')),
      el('td', { dataset: { label: '状态' } }, statusNode),
      el('td', { dataset: { label: '有效期' } }, validity),
      el('td', { dataset: { label: '已用 / 上限' } }, usage),
      el('td', { dataset: { label: '操作' } }, el('div', { class: 'table-actions' }, actionNode))
    ));
  });
  table.appendChild(tbody);
  fragment.appendChild(el('div', { class: 'table-wrap' }, table));
  fragment.appendChild(el('div', { class: 'table-footnote' },
    el('span', {}, '“在有效票池”由界面按当前时间推导：ACTIVE、有效期命中且 entriesUsed < maxEntries。'),
    el('span', {}, `共 ${items.length} 条`)
  ));
  return fragment;
}

function renderEnrollments() {
  const region = $id('enrollmentsState');
  const count = $id('enrollmentsCount');
  if (!region) return;
  if (count) count.textContent = '';
  const st = state.enrollments;
  if (st.status === 'loading') {
    region.replaceChildren(buildLoadingBlock('正在读取建档列表…'));
    return;
  }
  if (st.status === 'error') {
    region.replaceChildren(buildErrorState('建档列表加载失败', st.error, { retryAction: 'refresh-enrollments' }));
    return;
  }
  if (count) count.textContent = st.items.length ? `共 ${st.items.length} 条` : '';
  if (!st.items.length) {
    region.replaceChildren(emptyState('还没有建档记录', '先到“游客建档”提交第一份建档；成功后这里会显示票码、状态、有效期和次数。', {
      compact: true, glyph: '+', action: 'goto-enroll', actionLabel: '去游客建档',
    }));
    return;
  }
  region.replaceChildren(buildEnrollmentTable(st.items));
}

function renderVerifications() {
  const region = $id('verificationsState');
  const updated = $id('verificationsUpdated');
  if (!region) return;
  if (updated) updated.textContent = '';
  const st = state.verifications;
  if (st.status === 'loading') {
    region.replaceChildren(buildLoadingBlock('正在读取最近核验记录…'));
    return;
  }
  if (st.status === 'error') {
    region.replaceChildren(buildErrorState('最近核验记录读取失败', st.error, { retryAction: 'refresh-verifications' }));
    return;
  }
  if (updated && st.updatedAt) updated.textContent = `更新于 ${formatDateTime(st.updatedAt, { timeOnly: true })}`;
  if (!st.items.length) {
    region.replaceChildren(emptyState('还没有核验记录', '在闸机核验页提交一次抓拍后，记录会自动出现在这里。', { compact: true, glyph: '≡' }));
    return;
  }
  region.replaceChildren(buildVerificationTable(st.items));
}

function renderAudit() {
  const region = $id('auditState');
  const count = $id('auditCount');
  if (!region) return;
  if (count) count.textContent = '';
  const st = state.audit;
  if (st.status === 'loading') {
    region.replaceChildren(buildLoadingBlock('正在读取审计记录…'));
    return;
  }
  if (st.status === 'error') {
    region.replaceChildren(buildErrorState('审计记录读取失败', st.error, { retryAction: 'refresh-audit' }));
    return;
  }
  if (count) count.textContent = st.items.length ? `${st.items.length} 条` : '';
  if (!st.items.length) {
    region.replaceChildren(emptyState('暂无配置变更记录', '在后台设置保存模式后，这里会出现最新的审计记录。', { compact: true, glyph: '≡' }));
    return;
  }



  const list = el('ol', { class: 'audit-list' });
  st.items.forEach((item) => {
    const entry = item && typeof item === 'object' ? item : {};
    const at = entry.at || null;
    list.appendChild(el('li', { class: 'audit-item' },
      el('div', { class: 'audit-copy' },
        el('time', { class: 'audit-time', dateTime: at, title: at }, formatDateTime(at)),
        el('p', { class: 'audit-message' }, entry.message ? String(entry.message) : '（无摘要）'),
        entry.action ? el('code', { class: 'audit-action' }, String(entry.action)) : null
      )
    ));
  });
  region.replaceChildren(list);
}

function renderEnrollResult() {
  const region = $id('enrollResult');
  if (!region) return;
  const st = state.enrollResult;
  if (st.status === 'loading') {
    region.replaceChildren(buildLoadingState('正在评估照片质量并建档…', '上传、质量门禁与特征提取均由本机服务处理，请稍候。'));
    return;
  }
  if (st.status === 'error') {
    region.replaceChildren(buildErrorState('建档请求失败', st.error || new Error('未知错误')));
    return;
  }
  if (st.status === 'ready') region.replaceChildren(buildEnrollReady(st.data));
}

function renderVerifyResult() {
  const region = $id('verifyResult');
  if (!region) return;
  const st = state.verifyResult;
  if (st.status === 'loading') {
    region.replaceChildren(buildLoadingState('正在核验抓拍照片…', '服务端将先过抓拍质量门禁，再按有效模式比对。'));
    return;
  }
  if (st.status === 'error') {
    region.replaceChildren(buildErrorState('核验请求失败', st.error || new Error('未知错误')));
    return;
  }
  if (st.status === 'ready') region.replaceChildren(buildVerifyDecision(st.data));
}

function revealResultCard(cardId) {
  const card = typeof cardId === 'string' ? $id(cardId) : cardId;
  if (!card) return;
  try {
    if (window.matchMedia('(max-width: 980px)').matches) {
      const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      card.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
    }
  } catch { /* scrolling is an enhancement only */ }
}


/* ------------------------------ API helper & loaders ------------------------------ */

async function apiRequest(path, options = {}) {
  const method = options.method || 'GET';
  const headers = Object.assign({ Accept: 'application/json' }, options.headers || {});
  const init = { method, headers };
  if (options.body instanceof FormData) {
    init.body = options.body;
  } else if (options.body !== undefined && options.body !== null) {
    headers['Content-Type'] = 'application/json';
    init.body = JSON.stringify(options.body);
  }

  let response;
  try {
    response = await fetch(path, init);
  } catch (cause) {
    const suffix = cause && cause.message ? `（${cause.message}）` : '';
    const networkError = new Error(`无法连接后端服务，请确认本机后端已启动。${suffix}`);
    networkError.code = 'NETWORK_ERROR';
    networkError.status = 0;
    throw networkError;
  }

  let data = null;
  const contentType = response.headers.get('content-type') || '';
  try {
    if (contentType.includes('json')) {
      data = await response.json();
    } else {
      const text = await response.text();
      if (text) { try { data = JSON.parse(text); } catch { data = null; } }
    }
  } catch { data = null; }

  if (!response.ok) {
    const fallback = `请求失败（HTTP ${response.status}）`;
    const apiMessage = data && data.error && typeof data.error.message === 'string' && data.error.message.trim()
      ? data.error.message : '';
    const error = new Error(apiMessage || fallback);
    error.code = data && data.error && data.error.code ? String(data.error.code) : `HTTP_${response.status}`;
    error.status = response.status;
    throw error;
  }

  if (data === null) {
    if (response.status === 204) return {};
    const shapeError = new Error('服务端返回了无法解析的响应。');
    shapeError.code = 'INVALID_RESPONSE';
    shapeError.status = response.status;
    throw shapeError;
  }
  return data;
}

async function loadHealth(opts = {}) {
  const my = ++seq.health;
  state.health = { status: 'loading', data: null, error: null };
  renderHealth();
  try {
    const data = await apiRequest('/api/health');
    if (my !== seq.health) return;
    state.health = { status: 'ready', data, error: null };
  } catch (err) {
    if (my !== seq.health) return;
    state.health = { status: 'error', data: null, error: err };
    if (opts.notify) showToast('健康检查失败：' + (err.message || '未知错误'), 'error');
  }
  renderHealth();
}

async function loadConfig() {
  if (state.config.saving) return;
  const my = ++seq.config;
  state.config.status = 'loading';
  state.config.error = null;
  state.config.data = null;
  state.config.notice = null;
  renderConfig();
  try {
    const data = await apiRequest('/api/admin/config');
    if (my !== seq.config) return;
    state.config.status = 'ready';
    state.config.data = data;
  } catch (err) {
    if (my !== seq.config) return;
    state.config.status = 'error';
    state.config.error = err;
    state.config.data = null;
  }
  renderConfig();
}

async function loadEnrollments() {
  const my = ++seq.enrollments;
  state.enrollments.status = 'loading';
  state.enrollments.error = null;
  renderEnrollments();
  syncRefreshButtons();
  try {
    const data = await apiRequest('/api/enrollments');
    if (my !== seq.enrollments) return;
    state.enrollments.items = data && Array.isArray(data.items) ? data.items : [];
    state.enrollments.status = 'ready';
    state.enrollments.updatedAt = new Date();
  } catch (err) {
    if (my !== seq.enrollments) return;
    state.enrollments.status = 'error';
    state.enrollments.error = err;
  }
  renderEnrollments();
  syncRefreshButtons();
}

async function loadVerifications() {
  const my = ++seq.verifications;
  state.verifications.status = 'loading';
  state.verifications.error = null;
  renderVerifications();
  syncRefreshButtons();
  try {
    const data = await apiRequest('/api/verifications?limit=10');
    if (my !== seq.verifications) return;
    state.verifications.items = data && Array.isArray(data.items) ? data.items : [];
    state.verifications.status = 'ready';
    state.verifications.updatedAt = new Date();
  } catch (err) {
    if (my !== seq.verifications) return;
    state.verifications.status = 'error';
    state.verifications.error = err;
  }
  renderVerifications();
  syncRefreshButtons();
}

async function loadAudit() {
  const my = ++seq.audit;
  state.audit.status = 'loading';
  state.audit.error = null;
  renderAudit();
  syncRefreshButtons();
  try {
    const data = await apiRequest('/api/admin/audit?limit=20');
    if (my !== seq.audit) return;
    state.audit.items = data && Array.isArray(data.items) ? data.items : [];
    state.audit.status = 'ready';
    state.audit.updatedAt = new Date();
  } catch (err) {
    if (my !== seq.audit) return;
    state.audit.status = 'error';
    state.audit.error = err;
  }
  renderAudit();
  syncRefreshButtons();
}


/* ------------------------------ Tabs ------------------------------ */

function activateTab(name, opts = {}) {
  if (!TABS.includes(name)) name = 'enroll';
  state.activeTab = name;
  document.querySelectorAll('[role="tab"]').forEach((tab) => {
    const selected = tab.dataset.tab === name;
    tab.setAttribute('aria-selected', selected ? 'true' : 'false');
    tab.tabIndex = selected ? 0 : -1;
  });
  document.querySelectorAll('[role="tabpanel"]').forEach((panel) => {
    panel.hidden = panel.dataset.panel !== name;
  });
  if (opts.focusTab) {
    const tab = $id(`tab-${name}`);
    if (tab) tab.focus();
  }
  if (opts.updateHash !== false) {
    const nextHash = `#${name}`;
    if (location.hash !== nextHash) {
      try { history.replaceState(null, '', nextHash); } catch { location.hash = name; }
    }
  }
}

function handleTabKeydown(event) {
  const index = TABS.indexOf(event.currentTarget.dataset.tab);
  if (index < 0) return;
  let next = null;
  if (event.key === 'ArrowRight') next = (index + 1) % TABS.length;
  else if (event.key === 'ArrowLeft') next = (index - 1 + TABS.length) % TABS.length;
  else if (event.key === 'Home') next = 0;
  else if (event.key === 'End') next = TABS.length - 1;
  if (next === null) return;
  event.preventDefault();
  activateTab(TABS[next], { focusTab: true, updateHash: true });
}

function initTabs() {
  const requested = location.hash.replace(/^#/, '');
  const initial = TABS.includes(requested) ? requested : 'enroll';
  document.querySelectorAll('[role="tab"]').forEach((tab) => {
    tab.addEventListener('click', () => activateTab(tab.dataset.tab, { updateHash: true }));
    tab.addEventListener('keydown', handleTabKeydown);
  });
  activateTab(initial, { updateHash: true });
  window.addEventListener('hashchange', () => {
    const name = location.hash.replace(/^#/, '');
    if (TABS.includes(name) && name !== state.activeTab) activateTab(name, { updateHash: false });
  });
}

/* ------------------------------ Form busy helpers ------------------------------ */

function setEnrollBusy(busy) {
  state.enrollBusy = Boolean(busy);
  const fields = $id('enrollFields'); if (fields) fields.disabled = Boolean(busy);
  const button = $id('enrollSubmit');
  setButtonLoading(button, busy, { idleLabel: '提交建档', busyLabel: '正在评估并建档…' });
  const form = $id('enrollForm'); if (form) form.setAttribute('aria-busy', busy ? 'true' : 'false');
}

function setVerifyBusy(busy) {
  state.verifyBusy = Boolean(busy);
  const fields = $id('verifyFields'); if (fields) fields.disabled = Boolean(busy);
  const button = $id('verifySubmit');
  setButtonLoading(button, busy, { idleLabel: '开始核验', busyLabel: '正在核验…' });
  const form = $id('verifyForm'); if (form) form.setAttribute('aria-busy', busy ? 'true' : 'false');
}

/* ------------------------------ Enrollment submit ------------------------------ */

function validateEnrollInput() {
  const ticketEl = $id('enrollTicket');
  const consentEl = $id('enrollConsent');
  const fromEl = $id('enrollValidFrom');
  const toEl = $id('enrollValidTo');
  const maxEl = $id('enrollMaxEntries');
  const ticket = ticketEl.value.trim();
  let firstFocus = null;
  const missing = [];

  if (!ticket) {
    missing.push('填写票码');
    ticketEl.setAttribute('aria-invalid', 'true');
    if (!firstFocus) firstFocus = ticketEl;
  }
  if (!consentEl.checked) {
    missing.push('勾选同意告知');
    $id('enrollConsentBox').classList.add('is-invalid');
    if (!firstFocus) firstFocus = consentEl;
  }
  if (!files.enroll) {
    missing.push('选择人脸照片');
    setDropzoneInvalid('enroll', true);
    if (!firstFocus) {
      const pick = $id('enrollDropzone').querySelector('[data-file-pick]');
      if (pick) firstFocus = pick;
    }
  }

  let advancedError = '';
  let fromDate = null;
  let toDate = null;
  let maxEntries = null;

  if (fromEl.value) {
    fromDate = parseDate(fromEl.value);
    if (!fromDate) {
      advancedError = '生效时间格式无效，请重新选择。';
      fromEl.setAttribute('aria-invalid', 'true');
      if (!firstFocus) firstFocus = fromEl;
    }
  }
  if (toEl.value) {
    toDate = parseDate(toEl.value);
    if (!toDate) {
      advancedError = '失效时间格式无效，请重新选择。';
      toEl.setAttribute('aria-invalid', 'true');
      if (!firstFocus) firstFocus = toEl;
    }
  }
  if (fromDate && toDate && toDate.getTime() <= fromDate.getTime()) {
    advancedError = '失效时间必须晚于生效时间。';
    toEl.setAttribute('aria-invalid', 'true');
    if (!firstFocus) firstFocus = toEl;
  }
  const maxRaw = maxEl.value.trim();
  if (maxRaw !== '') {
    const numeric = Number(maxRaw);
    if (!/^\d+$/.test(maxRaw) || !Number.isSafeInteger(numeric) || numeric < 1) {
      advancedError = '可通行次数上限须为不小于 1 的整数。';
      maxEl.setAttribute('aria-invalid', 'true');
      if (!firstFocus) firstFocus = maxEl;
    } else {
      maxEntries = numeric;
    }
  }

  const missingText = missing.length ? `请先${missing.join('、')}。` : '';
  const message = [missingText, advancedError].filter(Boolean).join(' ');
  return { valid: !message, message, focus: firstFocus, ticket, fromDate, toDate, maxEntries };
}

async function handleEnrollSubmit(event) {
  event.preventDefault();
  if (state.enrollBusy) return;
  clearFormAlert('enroll');
  clearInvalidMarks('enroll');

  const check = validateEnrollInput();
  if (!check.valid) {
    showFormAlert('enroll', check.message || '请检查必填信息。');
    if (check.focus) check.focus.focus();
    return;
  }
  const chosen = files.enroll;
  if (!chosen || !chosen.file) return;

  const formData = new FormData();
  formData.append('image', chosen.file, chosen.file.name || 'image');
  formData.append('ticketCode', check.ticket);
  formData.append('consent', 'true');
  if (check.fromDate) formData.append('validFrom', check.fromDate.toISOString());
  if (check.toDate) formData.append('validTo', check.toDate.toISOString());
  if (check.maxEntries !== null) formData.append('maxEntries', String(check.maxEntries));

  setEnrollBusy(true);
  state.enrollResult = { status: 'loading', data: null, error: null };
  renderEnrollResult();
  try {
    const data = await apiRequest('/api/enrollments', { method: 'POST', body: formData });
    state.enrollResult = { status: 'ready', data, error: null };
    renderEnrollResult();
    revealResultCard('enrollResultCard');
    if (data && data.accepted === true) {
      showToast('建档成功，可前往闸机核验。', 'success');
      void loadEnrollments();
    } else if (data) {
      showToast(data.message || '照片未通过质量门禁，本次未建档。', 'warning');
    }
  } catch (err) {
    state.enrollResult = { status: 'error', data: null, error: err };
    renderEnrollResult();
    revealResultCard('enrollResultCard');
    showFormAlert('enroll', err.message || '建档请求失败');
    showToast('建档请求失败：' + (err.message || '未知错误'), 'error');
  } finally {
    setEnrollBusy(false);
  }
}

/* ------------------------------ Verification submit ------------------------------ */

async function handleVerifySubmit(event) {
  event.preventDefault();
  if (state.verifyBusy) return;
  clearFormAlert('verify');
  clearInvalidMarks('verify');

  if (!files.verify) {
    setDropzoneInvalid('verify', true);
    showFormAlert('verify', '请先选择一张抓拍照片。');
    const pick = $id('verifyDropzone').querySelector('[data-file-pick]');
    if (pick) pick.focus();
    return;
  }

  const gateId = $id('verifyGateId').value.trim() || 'GATE-001';
  const ticketCode = $id('verifyTicketCode').value.trim();
  const formData = new FormData();
  formData.append('image', files.verify.file, files.verify.file.name || 'capture');
  formData.append('gateId', gateId);
  if (ticketCode) formData.append('ticketCode', ticketCode);

  setVerifyBusy(true);
  state.verifyResult = { status: 'loading', data: null, error: null };
  renderVerifyResult();
  try {
    const data = await apiRequest('/api/verifications', { method: 'POST', body: formData });
    state.verifyResult = { status: 'ready', data, error: null };
    renderVerifyResult();
    revealResultCard('verifyResultCard');
    void loadVerifications();
    if (data && data.decision === 'PASS') void loadEnrollments();
  } catch (err) {
    state.verifyResult = { status: 'error', data: null, error: err };
    renderVerifyResult();
    revealResultCard('verifyResultCard');
    showFormAlert('verify', err.message || '核验请求失败');
    showToast('核验请求失败：' + (err.message || '未知错误'), 'error');
  } finally {
    setVerifyBusy(false);
  }
}

/* ------------------------------ Config save ------------------------------ */

async function handleConfigSubmit(event) {
  event.preventDefault();
  if (state.config.status !== 'ready' || state.config.saving) return;
  const form = event.currentTarget;
  const fieldset = form.querySelector('#modeFieldset');
  const saveButton = form.querySelector('#configSaveBtn');
  const selected = form.querySelector('input[name="mode"]:checked');
  if (!selected || !Object.prototype.hasOwnProperty.call(MODE_META, selected.value)) {
    showConfigSaveError(form, '请选择一种核验模式。');
    return;
  }
  clearConfigSaveError(form);
  const mode = selected.value;
  const notice = form.querySelector('.config-notice');
  if (notice) notice.remove();
  state.config.notice = null;
  state.config.saving = true;
  if (fieldset) fieldset.disabled = true;
  setButtonLoading(saveButton, true, { idleLabel: '保存模式', busyLabel: '正在保存…' });
  form.setAttribute('aria-busy', 'true');
  syncRefreshButtons();

  try {
    const updated = await apiRequest('/api/admin/config', { method: 'PUT', body: { mode } });
    state.config.saving = false;
    state.config.status = 'ready';
    state.config.data = updated;
    state.config.error = null;
    const savedMode = updated && updated.mode ? updated.mode : mode;
    const version = updated && updated.version !== undefined && updated.version !== null ? updated.version : '—';
    state.config.notice = {
      tone: 'success',
      message: `已保存：模式 ${modeInfo(savedMode).name}（${savedMode}）· 配置版本 v${version}`,
    };
    renderConfig();
    showToast(`模式已保存为 ${modeInfo(savedMode).short} · 配置版本 v${version}`, 'success');
    void loadAudit();
  } catch (err) {
    state.config.saving = false;
    if (fieldset) fieldset.disabled = false;
    setButtonLoading(saveButton, false, { idleLabel: '保存模式' });
    form.setAttribute('aria-busy', 'false');
    syncRefreshButtons();
    showConfigSaveError(form, err.message || '保存失败');
    showToast('保存模式失败：' + (err.message || '未知错误'), 'error');
  }
}


/* ------------------------------ Revoke dialog ------------------------------ */

function openRevokeDialog(enrollmentId, ticketCode) {
  if (!enrollmentId || state.revoking) return;
  state.pendingRevoke = { enrollmentId, ticketCode: ticketCode || '' };
  const ticketEl = $id('revokeDialogTicket');
  if (ticketEl) ticketEl.textContent = ticketCode || enrollmentId;
  const dialog = $id('revokeDialog');
  if (dialog && typeof dialog.showModal === 'function') {
    if (!dialog.open) dialog.showModal();
  } else if (window.confirm('撤销这份建档？撤销后该票码将不再参与闸机比对。')) {
    void confirmRevoke();
  } else {
    state.pendingRevoke = null;
  }
}

async function confirmRevoke() {
  if (state.revoking || !state.pendingRevoke) return;
  const { enrollmentId, ticketCode } = state.pendingRevoke;
  state.revoking = true;
  const dialog = $id('revokeDialog');
  const confirmButton = $id('revokeConfirmBtn');
  const cancelButton = $id('revokeCancelBtn');
  setButtonLoading(confirmButton, true, { idleLabel: '确认撤销', busyLabel: '正在撤销…' });
  if (cancelButton) cancelButton.disabled = true;
  if (dialog) dialog.setAttribute('aria-busy', 'true');

  try {
    await apiRequest(`/api/enrollments/${encodeURIComponent(enrollmentId)}`, { method: 'DELETE' });
    state.revoking = false;
    state.pendingRevoke = null;
    setButtonLoading(confirmButton, false, { idleLabel: '确认撤销' });
    if (cancelButton) cancelButton.disabled = false;
    if (dialog) {
      dialog.setAttribute('aria-busy', 'false');
      if (dialog.open) dialog.close();
    }
    showToast(`已撤销建档${ticketCode ? '：' + ticketCode : ''}`, 'success');
    void loadEnrollments();
  } catch (err) {
    state.revoking = false;
    state.pendingRevoke = null;
    setButtonLoading(confirmButton, false, { idleLabel: '确认撤销' });
    if (cancelButton) cancelButton.disabled = false;
    if (dialog) {
      dialog.setAttribute('aria-busy', 'false');
      if (dialog.open) dialog.close();
    }
    showToast('撤销失败：' + (err.message || '未知错误'), 'error');
  }
}

/* ------------------------------ Cross-tab links ------------------------------ */

function scrollIntoViewForUser(target) {
  if (!target) return;
  try {
    const reduce = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    target.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'center' });
  } catch { /* optional enhancement */ }
}

function goToVerify(ticket) {
  activateTab('verify', { updateHash: true });
  clearFormAlert('verify');
  clearInvalidMarks('verify');
  const input = $id('verifyTicketCode');
  if (!input) return;
  if (ticket) input.value = ticket;
  updateRoutePreview();
  input.focus({ preventScroll: true });
  scrollIntoViewForUser(input);
  if (ticket) showToast(`已带入票码 ${ticket}，请选择抓拍照片。`, 'info', { duration: 3200 });
}

function goToEnroll() {
  activateTab('enroll', { updateHash: true });
  const input = $id('enrollTicket');
  if (!input) return;
  input.focus({ preventScroll: true });
  scrollIntoViewForUser(input);
}

/* ------------------------------ Event delegation / wiring ------------------------------ */

function handleAction(trigger) {
  const action = trigger.dataset.action;
  switch (action) {
    case 'refresh-config':
      if (!state.config.saving) void loadConfig();
      break;
    case 'refresh-verifications':
      void loadVerifications();
      break;
    case 'refresh-enrollments':
      void loadEnrollments();
      break;
    case 'refresh-audit':
      void loadAudit();
      break;
    case 'retry-health':
      if (state.health.status !== 'loading') void loadHealth({ notify: true });
      break;
    case 'goto-verify':
      goToVerify(trigger.dataset.ticket || '');
      break;
    case 'goto-enroll':
      goToEnroll();
      break;
    case 'revoke-enrollment':
      openRevokeDialog(trigger.dataset.enrollmentId || '', trigger.dataset.ticketCode || '');
      break;
    default:
      break;
  }
}

function handleDocumentClick(event) {
  const target = event.target instanceof Element ? event.target : null;
  if (!target) return;

  const pick = target.closest('[data-file-pick]');
  if (pick) {
    const kind = pick.dataset.filePick;
    if (!isFieldLocked(kind)) {
      const input = $id(FILE_UI[kind].input);
      if (input) input.click();
    }
    return;
  }

  const clear = target.closest('[data-file-clear]');
  if (clear) {
    const kind = clear.dataset.fileClear;
    if (!isFieldLocked(kind)) clearFile(kind);
    return;
  }

  const actionTrigger = target.closest('[data-action]');
  if (actionTrigger) handleAction(actionTrigger);
}

function bindEvents() {
  setupDropzone('enroll');
  setupDropzone('verify');

  $id('generateTicketBtn').addEventListener('click', handleGenerateTicket);
  $id('enrollForm').addEventListener('submit', handleEnrollSubmit);
  $id('verifyForm').addEventListener('submit', handleVerifySubmit);

  const onEnrollEdit = () => {
    if (state.enrollBusy) return;
    clearFormAlert('enroll');
    clearInvalidMarks('enroll');
  };
  $id('enrollForm').addEventListener('input', onEnrollEdit);
  $id('enrollForm').addEventListener('change', onEnrollEdit);

  const onVerifyEdit = (event) => {
    if (event.target && event.target.id === 'verifyTicketCode') updateRoutePreview();
    if (state.verifyBusy) return;
    clearFormAlert('verify');
    clearInvalidMarks('verify');
  };
  $id('verifyForm').addEventListener('input', onVerifyEdit);
  $id('verifyForm').addEventListener('change', onVerifyEdit);

  $id('healthChip').addEventListener('click', () => {
    if (state.health.status !== 'loading') void loadHealth({ notify: true });
  });

  document.addEventListener('click', handleDocumentClick);

  const dialog = $id('revokeDialog');
  if (dialog) {
    dialog.addEventListener('cancel', (event) => {
      if (state.revoking) { event.preventDefault(); return; }
      state.pendingRevoke = null;
    });
    dialog.addEventListener('close', () => {
      if (!state.revoking) state.pendingRevoke = null;
    });
    dialog.addEventListener('click', (event) => {
      if (event.target === dialog && !state.revoking) dialog.close();
    });
  }
  $id('revokeCancelBtn').addEventListener('click', () => {
    if (state.revoking) return;
    state.pendingRevoke = null;
    const d = $id('revokeDialog');
    if (d && d.open) d.close();
  });
  $id('revokeConfirmBtn').addEventListener('click', () => { void confirmRevoke(); });

  window.addEventListener('dragover', (event) => event.preventDefault());
  window.addEventListener('drop', (event) => event.preventDefault());
}

/* ------------------------------ Boot ------------------------------ */

function init() {
  initTabs();
  bindEvents();
  void loadHealth();
  void loadConfig();
  void loadEnrollments();
  void loadVerifications();
  void loadAudit();
}

if (document.readyState === 'loading') {
  document.addEventListener('DOMContentLoaded', init, { once: true });
} else {
  init();
}
