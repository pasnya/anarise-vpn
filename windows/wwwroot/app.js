// --- APP STATE ---
let appState = {
    vpnState: 'DISCONNECTED', // DISCONNECTED, CONNECTING, CONNECTED, ERROR
    selectedConfig: '',
    configHistory: [], // list of config strings
    externalConfigs: [], // list of { link, latency }
    externalCheckedAt: 0,
    externalLastAttempt: 0,
    verificationStatuses: {},
    pingResults: {}, // map of link -> latency
    pingLoading: {}, // map of link -> boolean
    logs: [],
    settings: {
        killSwitch: false,
        autostart: false,
        minimizeToTray: true,
        autoreconnect: true,
        bypassLan: true,
        socksPort: 20808,
        httpPort: 20809,
        proxyAuthEnabled: true,
        proxyUsername: '',
        proxyPassword: '',
        geoRoutingRules: '',
        vpnMode: false,
        systemProxy: true
    },
    downloadProgress: 0,
    downloading: false,
    stats: {
        uploadSpeed: 0,
        downloadSpeed: 0,
        totalUpload: 0,
        totalDownload: 0,
        duration: 0
    },
    exitIp: null, // { ip, country, countryCode, city }
    serverSearch: '',
    serverRegion: 'all'
};

const GEO_IP_CHOICES = [
    { value: 'ru', label: 'Россия (RU)' },
    { value: 'us', label: 'США (US)' },
    { value: 'de', label: 'Германия (DE)' },
    { value: 'gb', label: 'Великобритания (GB)' },
    { value: 'fr', label: 'Франция (FR)' },
    { value: 'nl', label: 'Нидерланды (NL)' },
    { value: 'fi', label: 'Финляндия (FI)' },
    { value: 'pl', label: 'Польша (PL)' },
    { value: 'tr', label: 'Турция (TR)' },
    { value: 'ua', label: 'Украина (UA)' },
    { value: 'kz', label: 'Казахстан (KZ)' },
    { value: 'cn', label: 'Китай (CN)' },
    { value: 'jp', label: 'Япония (JP)' },
    { value: 'ca', label: 'Канада (CA)' },
    { value: 'au', label: 'Австралия (AU)' }
];

const GEO_SITE_CHOICES = [
    { value: 'category-ru', label: 'Сайты России' },
    { value: 'cn', label: 'Сайты Китая' },
    { value: 'geolocation-!cn', label: 'Сайты вне Китая' },
    { value: 'category-ads-all', label: 'Реклама' },
    { value: 'google', label: 'Google' },
    { value: 'youtube', label: 'YouTube' },
    { value: 'netflix', label: 'Netflix' },
    { value: 'telegram', label: 'Telegram' },
    { value: 'twitter', label: 'X / Twitter' },
    { value: 'facebook', label: 'Facebook' },
    { value: 'github', label: 'GitHub' },
    { value: 'apple', label: 'Apple' },
    { value: 'microsoft', label: 'Microsoft' }
];

const GEO_ACTION_LABELS = { proxy: 'через VPN', direct: 'напрямую', block: 'заблокировать' };

// --- WEBVIEW2 / PHOTINO COMMUNICATION BRIDGE ---
function sendToHost(action, data = {}) {
    const payload = { action, ...data };
    if (window.chrome && window.chrome.webview && window.chrome.webview.postMessage) {
        window.chrome.webview.postMessage(payload);
    } else if (window.external && window.external.sendMessage) {
        window.external.sendMessage(JSON.stringify(payload));
    } else {
        console.log("Mock sending to host:", action, data);
    }
}

function updateGeoRuleChoices() {
    const typeSelect = document.getElementById('geo-rule-type');
    const valueSelect = document.getElementById('geo-rule-value');
    if (!typeSelect || !valueSelect) return;
    const choices = typeSelect.value === 'geoip' ? GEO_IP_CHOICES : GEO_SITE_CHOICES;
    valueSelect.replaceChildren();
    choices.forEach(choice => {
        const option = document.createElement('option');
        option.value = choice.value;
        option.textContent = choice.label;
        valueSelect.appendChild(option);
    });
    updateGeoRulePreview();
}

function updateGeoRulePreview() {
    const type = document.getElementById('geo-rule-type')?.value || 'geosite';
    const value = document.getElementById('geo-rule-value')?.value || 'category-ru';
    const action = document.getElementById('geo-rule-action')?.value || 'direct';
    const preview = document.getElementById('geo-rule-preview');
    if (preview) preview.textContent = `${type}:${value}=${action}`;
}

function renderGeoRulesList() {
    const textarea = document.getElementById('input-geo-routing-rules');
    const list = document.getElementById('geo-rules-list');
    if (!textarea || !list) return;
    list.replaceChildren();
    const entries = textarea.value.split(/\r?\n/)
        .map((line, index) => ({ line: line.trim(), index }))
        .filter(entry => entry.line && !entry.line.startsWith('#'));

    if (entries.length === 0) {
        const empty = document.createElement('span');
        empty.className = 'setting-desc';
        empty.textContent = 'Пока правил нет.';
        list.appendChild(empty);
        return;
    }

    entries.forEach(entry => {
        const row = document.createElement('div');
        row.className = 'geo-rule-item';
        const summary = document.createElement('div');
        summary.className = 'geo-rule-summary';
        const [matcher = '', action = ''] = entry.line.split('=', 2);
        const [type = '', value = ''] = matcher.split(':', 2);
        const choices = type === 'geoip' ? GEO_IP_CHOICES : GEO_SITE_CHOICES;
        const choice = choices.find(item => item.value === value);
        const title = document.createElement('span');
        title.textContent = `${choice?.label || matcher} — ${GEO_ACTION_LABELS[action] || action || 'действие не задано'}`;
        const code = document.createElement('code');
        code.textContent = entry.line;
        summary.append(title, code);
        const remove = document.createElement('button');
        remove.type = 'button';
        remove.className = 'geo-rule-remove';
        remove.title = 'Удалить правило';
        remove.setAttribute('aria-label', 'Удалить правило');
        remove.textContent = '×';
        remove.addEventListener('click', () => {
            const lines = textarea.value.split(/\r?\n/);
            lines.splice(entry.index, 1);
            saveGeoRoutingRules(lines.join('\n'));
        });
        row.append(summary, remove);
        list.appendChild(row);
    });
}

function saveGeoRoutingRules(value) {
    const textarea = document.getElementById('input-geo-routing-rules');
    if (!textarea) return;
    textarea.value = value;
    renderGeoRulesList();
    sendToHost('saveSetting', { name: 'geoRoutingRules', value });
}

function addGeoRoutingRule() {
    const textarea = document.getElementById('input-geo-routing-rules');
    const rule = document.getElementById('geo-rule-preview')?.textContent || '';
    if (!textarea || !rule) return;
    const matcher = rule.split('=')[0].toLowerCase();
    const existing = textarea.value.split(/\r?\n/).map(line => line.trim()).filter(Boolean);
    if (existing.some(line => line.split('=')[0].toLowerCase() === matcher)) {
        showToast('Для этой категории правило уже добавлено');
        return;
    }
    if (existing.filter(line => !line.startsWith('#')).length >= 32) {
        showToast('Можно добавить не более 32 правил');
        return;
    }
    existing.push(rule);
    saveGeoRoutingRules(existing.join('\n'));
}

// Receive messages from C# host
if (window.chrome && window.chrome.webview) {
    window.chrome.webview.addEventListener('message', event => {
        const msg = event.data;
        handleHostMessage(msg);
    });
} else if (window.external && window.external.receiveMessage) {
    window.external.receiveMessage(message => {
        try {
            const data = typeof message === 'string' ? JSON.parse(message) : message;
            handleHostMessage(data);
        } catch (e) {
            console.error("Failed to parse host message:", e);
        }
    });
}

function handleHostMessage(msg) {
    console.log("Received from host:", msg);
    switch (msg.action) {
        case 'updateState':
            updateVpnState(msg.state);
            break;
        case 'updateStats':
            updateTrafficStats(msg);
            break;
        case 'updateExitIp':
            updateExitIpCard(msg.exitIp);
            break;
        case 'updateHistory':
            appState.configHistory = msg.history || [];
            renderServersList();
            if (appState.configHistory.length === 0) {
                activateTab('tab-external');
            }
            break;
        case 'updateSelectedConfig':
            appState.selectedConfig = msg.link || '';
            updateActiveServerDisplay();
            break;
        case 'updatePing':
            appState.pingResults[msg.link] = msg.latency;
            appState.verificationStatuses[msg.link] = msg.verificationStatus || '';
            appState.pingLoading[msg.link] = false;
            updateServerPingBadge(msg.link, msg.latency, false);
            break;
        case 'updatePingLoading':
            appState.pingLoading[msg.link] = msg.loading;
            updateServerPingBadge(msg.link, null, msg.loading);
            break;
        case 'updateExternalConfigs':
            appState.externalConfigs = msg.configs || [];
            if (msg.checkedAt) appState.externalCheckedAt = Date.parse(msg.checkedAt);
            renderExternalConfigs();
            break;
        case 'updateExternalStatus':
            document.getElementById('external-status').innerText = msg.statusText;
            break;
        case 'updateExternalScanning':
            const cancelBtn = document.getElementById('btn-cancel-external');
            if (cancelBtn) {
                cancelBtn.classList.toggle('hidden', !msg.scanning);
            }
            break;
        case 'addLog':
            appendLogLine(msg.log);
            break;
        case 'setLogs':
            appState.logs = msg.logs || [];
            renderAllLogs();
            break;
        case 'downloadProgress':
            appState.downloading = msg.downloading;
            appState.downloadProgress = msg.progress;
            updateDownloadOverlay();
            break;
        case 'updateSettings':
            appState.settings = { ...appState.settings, ...msg.settings };
            syncSettingsUi();
            break;
        case 'showToast':
            showToast(msg.message);
            break;
        case 'updateAvailable':
            showUpdateDialog(msg.version, msg.url, msg.sha256);
            break;
        case 'updateInstallProgress':
            updateInstallStatus(msg.message || 'Подготовка обновления…', true);
            break;
        case 'updateInstallFailed':
            updateInstallStatus(msg.message || 'Не удалось установить обновление. Попробуйте ещё раз.', false, true);
            break;
        case 'updateInstallStarting':
            updateInstallStatus(msg.message || 'Приложение перезапустится после установки.', true);
            break;
    }
}

// --- DOM ELEMENTS ---
const screens = {
    main: document.getElementById('screen-main'),
    settings: document.getElementById('screen-settings')
};

// --- INITIALIZATION ---
document.addEventListener('DOMContentLoaded', () => {
    // Navigations
    document.getElementById('btn-settings').addEventListener('click', () => switchScreen('settings'));
    document.getElementById('btn-settings-back').addEventListener('click', () => switchScreen('main'));
    document.getElementById('btn-sidebar-settings').addEventListener('click', () => switchScreen('settings'));

    document.querySelectorAll('.sidebar-nav-item[data-nav-view]').forEach(btn => {
        btn.addEventListener('click', () => {
            const view = btn.dataset.navView;
            setMainView(view);
            const tabId = btn.dataset.navTab;
            if (tabId) {
                const tabButton = document.querySelector(`.tab-btn[data-tab="${tabId}"]`);
                if (tabButton) switchTab(tabButton, tabId);
            }
            document.querySelectorAll('.sidebar-nav-item').forEach(item => item.classList.remove('active'));
            btn.classList.add('active');
        });
    });

    document.getElementById('server-search-input').addEventListener('input', (e) => {
        appState.serverSearch = e.target.value.trim().toLowerCase();
        renderServersList();
    });
    document.querySelectorAll('.region-filter').forEach(btn => {
        btn.addEventListener('click', () => {
            appState.serverRegion = btn.dataset.region;
            document.querySelectorAll('.region-filter').forEach(item => item.classList.remove('active'));
            btn.classList.add('active');
            renderServersList();
        });
    });

    // Action buttons
    document.getElementById('btn-paste').addEventListener('click', () => sendToHost('pasteFromClipboard'));
    document.getElementById('btn-import-sub').addEventListener('click', openImportDialog);
    const cardActiveServer = document.getElementById('card-active-server');
    if (cardActiveServer) {
        cardActiveServer.addEventListener('click', () => {
            const serversTab = document.querySelector('.tab-btn[data-tab="tab-servers"]');
            if (serversTab) serversTab.click();
        });
    }
    document.getElementById('btn-connect').addEventListener('click', toggleConnection);

    // Refresh buttons
    document.getElementById('btn-refresh-pings').addEventListener('click', () => sendToHost('checkAllPings'));
    document.getElementById('btn-refresh-external').addEventListener('click', () => requestExternalRefresh(true));
    const cancelExternalBtn = document.getElementById('btn-cancel-external');
    if (cancelExternalBtn) {
        cancelExternalBtn.addEventListener('click', () => sendToHost('cancelExternal'));
    }

    // Copy logs
    document.getElementById('btn-copy-logs').addEventListener('click', () => {
        const text = appState.logs.join('\n');
        sendToHost('copyToClipboard', { text });
    });

    // Tabs
    document.querySelectorAll('.tab-btn').forEach(btn => {
        btn.addEventListener('click', (e) => {
            const tabId = e.currentTarget.getAttribute('data-tab');
            switchTab(e.currentTarget, tabId);
        });
    });

    // Dialog buttons
    document.getElementById('btn-dialog-cancel').addEventListener('click', closeImportDialog);
    const dialogInput = document.getElementById('input-sub-url');
    const dialogImportBtn = document.getElementById('btn-dialog-import');
    dialogInput.addEventListener('input', () => {
        dialogImportBtn.disabled = !dialogInput.value.trim();
    });
    dialogImportBtn.addEventListener('click', () => {
        const url = dialogInput.value.trim();
        if (url) {
            sendToHost('importSubscription', { url });
            closeImportDialog();
        }
    });

    // Settings elements
    document.getElementById('chk-kill-switch').addEventListener('change', (e) => {
        sendToHost('saveSetting', { name: 'killSwitch', value: e.target.checked });
    });
    document.getElementById('chk-autostart').addEventListener('change', (e) => {
        sendToHost('saveSetting', { name: 'autostart', value: e.target.checked });
    });
    const chkMinimizeToTray = document.getElementById('chk-minimize-to-tray');
    if (chkMinimizeToTray) {
        chkMinimizeToTray.addEventListener('change', (e) => {
            sendToHost('saveSetting', { name: 'minimizeToTray', value: e.target.checked });
        });
    }
    document.getElementById('chk-autoreconnect').addEventListener('change', (e) => {
        sendToHost('saveSetting', { name: 'autoreconnect', value: e.target.checked });
    });
    document.getElementById('chk-bypass-lan').addEventListener('change', (e) => {
        sendToHost('saveSetting', { name: 'bypassLan', value: e.target.checked });
    });
    document.getElementById('btn-split-tunnel').addEventListener('click', (e) => {
        if (e.target.closest('.toggle-switch')) return;
        const chk = document.getElementById('chk-bypass-lan');
        chk.checked = !chk.checked;
        sendToHost('saveSetting', { name: 'bypassLan', value: chk.checked });
    });

    document.getElementById('chk-proxy-auth').addEventListener('change', (e) => {
        sendToHost('saveSetting', { name: 'proxyAuthEnabled', value: e.target.checked });
    });

    document.getElementById('mode-tun').addEventListener('click', () => selectConnectionMode('tun'));
    document.getElementById('mode-system-proxy').addEventListener('click', () => selectConnectionMode('systemProxy'));

    // Port inputs (save on blur to avoid excessive messages)
    document.getElementById('input-socks-port').addEventListener('change', (e) => {
        const val = parseInt(e.target.value);
        if (val >= 1 && val <= 65535) {
            sendToHost('saveSetting', { name: 'socksPort', value: val });
        }
    });
    document.getElementById('input-http-port').addEventListener('change', (e) => {
        const val = parseInt(e.target.value);
        if (val >= 1 && val <= 65535) {
            sendToHost('saveSetting', { name: 'httpPort', value: val });
        }
    });
    document.getElementById('input-geo-routing-rules').addEventListener('change', (e) => {
        renderGeoRulesList();
        sendToHost('saveSetting', { name: 'geoRoutingRules', value: e.target.value });
    });
    document.getElementById('geo-rule-type').addEventListener('change', updateGeoRuleChoices);
    document.getElementById('geo-rule-value').addEventListener('change', updateGeoRulePreview);
    document.getElementById('geo-rule-action').addEventListener('change', updateGeoRulePreview);
    document.getElementById('btn-add-geo-rule').addEventListener('click', addGeoRoutingRule);
    updateGeoRuleChoices();
    renderGeoRulesList();

    // Update dialog buttons
    document.getElementById('btn-update-cancel').addEventListener('click', () => {
        if (appState.pendingUpdateVersion) {
            try {
                localStorage.setItem('dismissedUpdateVersion', appState.pendingUpdateVersion);
            } catch (e) {}
        }
        document.getElementById('dialog-update').classList.add('hidden');
    });

    // Request initial state from host
    sendToHost('appReady');
});

// --- SCREEN SWITCHING ---
function switchScreen(screenName) {
    Object.keys(screens).forEach(key => {
        if (key === screenName) {
            screens[key].classList.add('active');
        } else {
            screens[key].classList.remove('active');
        }
    });
}

// --- VIEW SWITCHING ON MAIN SCREEN ---
function setMainView(viewName) {
    const mainScreen = document.getElementById('screen-main');
    if (!mainScreen) return;
    mainScreen.classList.remove('view-dashboard', 'view-servers', 'view-diagnostics');
    if (viewName === 'servers') {
        mainScreen.classList.add('view-servers');
    } else if (viewName === 'diagnostics') {
        mainScreen.classList.add('view-diagnostics');
    } else {
        mainScreen.classList.add('view-dashboard');
    }
}

// --- TABS SYSTEM ---
function switchTab(clickedBtn, tabId) {
    document.querySelectorAll('.tab-btn').forEach(btn => btn.classList.remove('active'));
    document.querySelectorAll('.tab-pane').forEach(pane => pane.classList.remove('active'));

    clickedBtn.classList.add('active');
    document.getElementById(tabId).classList.add('active');

    // Sync sidebar state when bottom tabs are clicked
    if (tabId === 'tab-logs') {
        document.querySelectorAll('.sidebar-nav-item').forEach(item => {
            item.classList.toggle('active', item.dataset.navView === 'diagnostics');
        });
    } else if (tabId === 'tab-servers' || tabId === 'tab-external') {
        const currentActive = document.querySelector('.sidebar-nav-item.active');
        if (currentActive && currentActive.dataset.navView === 'diagnostics') {
            document.querySelectorAll('.sidebar-nav-item').forEach(item => {
                item.classList.toggle('active', item.dataset.navView === 'servers');
            });
        }
    }

    // Trigger actions when entering specific tabs
    if (tabId === 'tab-external') requestExternalRefresh();
}

function requestExternalRefresh(force = false) {
    const latest = Math.max(appState.externalCheckedAt, appState.externalLastAttempt);
    if (!force && (Date.now() - latest < 15 * 60 * 1000 || appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING')) return;
    appState.externalLastAttempt = Date.now();
    sendToHost('refreshExternal');
}

setInterval(() => {
    if (document.getElementById('tab-external')?.classList.contains('active')) {
        renderExternalConfigs();
        requestExternalRefresh();
    }
}, 60 * 1000);

function activateTab(tabId) {
    const btn = document.querySelector(`.tab-btn[data-tab="${tabId}"]`);
    if (btn) {
        switchTab(btn, tabId);
    }
}

// --- DIALOGS ---
function openImportDialog() {
    const dialog = document.getElementById('dialog-overlay-import') || document.getElementById('dialog-import');
    dialog.classList.remove('hidden');
    const input = document.getElementById('input-sub-url');
    input.value = '';
    input.focus();
    document.getElementById('btn-dialog-import').disabled = true;
}

function closeImportDialog() {
    const dialog = document.getElementById('dialog-overlay-import') || document.getElementById('dialog-import');
    dialog.classList.add('hidden');
}

function showUpdateDialog(version, url, sha256) {
    if (!version || !url) return;
    try {
        const dismissed = localStorage.getItem('dismissedUpdateVersion');
        if (dismissed === version) return;
    } catch (e) {}

    appState.pendingUpdateVersion = version;
    appState.pendingUpdateSha256 = sha256 || null;
    const dialog = document.getElementById('dialog-update');
    if (dialog) {
        document.getElementById('update-dialog-text').innerText = `Доступна новая версия приложения: v${version}. Скачать и установить её сейчас?`;
        updateInstallStatus(`Доступна новая версия приложения: v${version}. Скачать и установить её сейчас?`, false);
        
        const downloadBtn = document.getElementById('btn-update-download');
        const newDownloadBtn = downloadBtn.cloneNode(true);
        downloadBtn.parentNode.replaceChild(newDownloadBtn, downloadBtn);
        
        newDownloadBtn.addEventListener('click', () => {
            newDownloadBtn.disabled = true;
            newDownloadBtn.innerText = 'Подготовка…';
            updateInstallStatus('Подключение к серверу обновлений…', true);
            sendToHost('installUpdate', { url, version, sha256: appState.pendingUpdateSha256 });
        });
        
        dialog.classList.remove('hidden');
    }
}

function updateInstallStatus(message, inProgress, allowRetry = false) {
    const text = document.getElementById('update-dialog-text');
    const button = document.getElementById('btn-update-download');
    if (text) text.innerText = message;
    if (button) {
        button.disabled = inProgress;
        button.innerText = inProgress ? 'Установка…' : allowRetry ? 'Повторить' : 'Скачать и установить';
    }
    const cancelButton = document.getElementById('btn-update-cancel');
    if (cancelButton) cancelButton.disabled = inProgress;
}

// --- CONNECTION MANAGER ---
function toggleConnection() {
    if (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING') {
        sendToHost('disconnect');
    } else if (appState.vpnState === 'DISCONNECTED' || appState.vpnState === 'ERROR') {
        sendToHost('connect');
    }
}

function setConnectBtnText(text) {
    const btn = document.getElementById('btn-connect');
    if (!btn) return;
    const label = btn.querySelector('.connect-btn-label');
    if (label) {
        label.innerText = text;
    } else {
        btn.innerText = text;
    }
}

function updateVpnState(state) {
    appState.vpnState = state;
    updateConnectionModeUi();
    const label = document.getElementById('status-label');
    const btn = document.getElementById('btn-connect');
    const headline = document.getElementById('zen-status-headline');
    const subline = document.getElementById('zen-status-subline');
    const zenDot = document.querySelector('.zen-status-dot');

    if (label) label.className = 'status-text ' + state.toLowerCase();
    if (zenDot) zenDot.className = 'zen-status-dot ' + state.toLowerCase();
    const sidebarTitle = document.getElementById('sidebar-status-title');
    const sidebarSubtitle = document.getElementById('sidebar-status-subtitle');
    const sidebarDot = document.querySelector('.sidebar-status-dot');
    
    switch (state) {
        case 'DISCONNECTED':
            if (label) label.innerText = 'Отключено';
            if (headline) headline.innerText = 'Отключено';
            if (subline) subline.innerText = 'Интернет работает напрямую';
            setConnectBtnText('Подключиться');
            if (btn) btn.className = 'connect-btn';
            hideStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = 'Соединение выключено';
            if (sidebarSubtitle) sidebarSubtitle.innerText = 'Интернет работает напрямую';
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot';
            break;
        case 'CONNECTING':
            if (label) label.innerText = 'Подключение...';
            if (headline) headline.innerText = 'Подключаемся...';
            if (subline) subline.innerText = 'Устанавливаем туннель';
            setConnectBtnText('Прервать');
            if (btn) btn.className = 'connect-btn connecting';
            if (sidebarTitle) sidebarTitle.innerText = 'Подключаемся';
            if (sidebarSubtitle) sidebarSubtitle.innerText = 'Устанавливаем соединение';
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot connecting';
            break;
        case 'CONNECTED':
            if (label) label.innerText = 'Подключено';
            if (headline) headline.innerText = 'Подключено';
            if (subline) subline.innerText = appState.selectedConfig ? getDisplayLabel(appState.selectedConfig) : 'Туннель активен';
            setConnectBtnText('Отключить');
            if (btn) btn.className = 'connect-btn connected';
            showStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = 'Соединение включено';
            if (sidebarSubtitle) sidebarSubtitle.innerText = 'Туннель работает';
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot connected';
            break;
        case 'ERROR':
            if (label) label.innerText = 'Ошибка';
            if (headline) headline.innerText = 'Не удалось подключиться';
            if (subline) subline.innerText = 'Попробуйте другой сервер';
            setConnectBtnText('Подключиться');
            if (btn) btn.className = 'connect-btn error';
            hideStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = 'Не удалось подключиться';
            if (sidebarSubtitle) sidebarSubtitle.innerText = 'Откройте диагностику';
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot error';
            break;
    }
}

function showStatsContainerDetails() {
    document.getElementById('stat-total-upload-container').classList.remove('hidden');
    document.getElementById('stat-total-download-container').classList.remove('hidden');
    document.getElementById('connection-duration-card').classList.remove('hidden');
}

function hideStatsContainerDetails() {
    document.getElementById('stat-total-upload-container').classList.add('hidden');
    document.getElementById('stat-total-download-container').classList.add('hidden');
    document.getElementById('connection-duration-card').classList.add('hidden');
    document.getElementById('exit-ip-card').classList.add('hidden');
}

// --- ACTIVE SERVER DISPLAY ---
function updateActiveServerDisplay() {
    const label = document.getElementById('active-server-name');
    const subline = document.getElementById('zen-status-subline');
    if (appState.selectedConfig) {
        const text = getDisplayLabel(appState.selectedConfig);
        if (label) label.innerText = text;
        if (appState.vpnState === 'CONNECTED' && subline) {
            subline.innerText = text;
        }
    } else {
        if (label) label.innerText = 'Сервер не выбран';
    }
    // Re-render server list to highlight active configuration
    renderServersList();
}

// --- EXIT IP CARD ---
function updateExitIpCard(info) {
    const card = document.getElementById('exit-ip-card');
    if (info) {
        card.classList.remove('hidden');
        document.getElementById('exit-ip-addr').innerText = info.ip || '127.0.0.1';
        
        const flag = getFlagEmoji(info.countryCode);
        document.getElementById('exit-ip-flag').innerText = flag;
        
        let locText = info.country || 'Unknown Country';
        if (info.city) locText += `, ${info.city}`;
        document.getElementById('exit-ip-loc').innerText = locText;
    } else {
        card.classList.add('hidden');
    }
}

// --- STATISTICS ---
function updateTrafficStats(msg) {
    document.getElementById('stat-upload-speed').innerText = formatSpeed(msg.uploadSpeed);
    document.getElementById('stat-download-speed').innerText = formatSpeed(msg.downloadSpeed);
    document.getElementById('stat-total-upload').innerText = formatBytes(msg.totalUpload);
    document.getElementById('stat-total-download').innerText = formatBytes(msg.totalDownload);
    document.getElementById('stat-duration').innerText = formatDuration(msg.duration);
}

// --- DOWNLOAD OVERLAY ---
function updateDownloadOverlay() {
    const overlay = document.getElementById('overlay-download');
    if (appState.downloading) {
        overlay.classList.remove('hidden');
        document.getElementById('download-progress-fill').style.width = appState.downloadProgress + '%';
        document.getElementById('download-percentage').innerText = appState.downloadProgress + '%';
    } else {
        overlay.classList.add('hidden');
    }
}

// --- SETTINGS SYNC ---
function syncSettingsUi() {
    document.getElementById('chk-kill-switch').checked = appState.settings.killSwitch;
    document.getElementById('chk-autostart').checked = appState.settings.autostart;
    const chkMinimizeToTray = document.getElementById('chk-minimize-to-tray');
    if (chkMinimizeToTray) {
        chkMinimizeToTray.checked = appState.settings.minimizeToTray !== false;
    }
    document.getElementById('chk-autoreconnect').checked = appState.settings.autoreconnect;
    document.getElementById('chk-bypass-lan').checked = appState.settings.bypassLan;
    document.getElementById('input-socks-port').value = appState.settings.socksPort || 20808;
    document.getElementById('input-http-port').value = appState.settings.httpPort || 20809;
    document.getElementById('chk-proxy-auth').checked = appState.settings.proxyAuthEnabled !== false;
    document.getElementById('input-proxy-user').value = appState.settings.proxyUsername || '';
    document.getElementById('input-proxy-password').value = appState.settings.proxyPassword || '';
    document.getElementById('input-geo-routing-rules').value = appState.settings.geoRoutingRules || '';
    updateGeoRuleChoices();
    renderGeoRulesList();
    updateConnectionModeUi();
}

function selectConnectionMode(mode) {
    if (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING') {
        showToast('Отключите VPN, чтобы сменить режим');
        return;
    }
    const vpnMode = mode === 'tun';
    const systemProxy = mode === 'systemProxy';
    if (!vpnMode && !systemProxy) return;
    if (appState.settings.vpnMode === vpnMode && appState.settings.systemProxy === systemProxy) return;

    appState.settings.vpnMode = vpnMode;
    appState.settings.systemProxy = systemProxy;
    updateConnectionModeUi();
    sendToHost('setConnectionMode', { mode });
}

function updateConnectionModeUi() {
    const tunButton = document.getElementById('mode-tun');
    const proxyButton = document.getElementById('mode-system-proxy');
    const note = document.getElementById('connection-mode-note');
    if (!tunButton || !proxyButton) return;

    const busy = appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING';
    const tunSelected = appState.settings.vpnMode === true;
    tunButton.setAttribute('aria-pressed', String(tunSelected));
    proxyButton.setAttribute('aria-pressed', String(!tunSelected));
    tunButton.disabled = busy;
    proxyButton.disabled = busy;
    if (note) note.innerText = busy
        ? 'Отключите VPN, чтобы сменить режим'
        : 'Выбор применяется при следующем подключении';
}

// --- RENDER LISTS ---
function renderServersList() {
    const list = document.getElementById('servers-list');
    list.innerHTML = '';

    if (appState.configHistory.length === 0) {
        list.innerHTML = '<div class="empty-state">Список серверов пуст</div>';
        return;
    }

    const filtered = appState.configHistory.filter(link => matchesServerFilter(link));
    document.getElementById('server-count').innerText = filtered.length;

    if (filtered.length === 0) {
        list.innerHTML = '<div class="empty-state">По выбранному фильтру серверы не найдены</div>';
        return;
    }

    filtered.forEach(link => {
        const isSelected = (link.trim() === appState.selectedConfig.trim());
        const ping = appState.pingResults[link];
        const loading = appState.pingLoading[link] === true;

        const card = createServerCard(link, isSelected, ping, loading, true, appState.verificationStatuses[link]);
        list.appendChild(card);
    });
}

function matchesServerFilter(link) {
    const haystack = `${getDisplayLabel(link)} ${getProtocolHost(link)} ${link}`.toLowerCase();
    if (appState.serverSearch && !haystack.includes(appState.serverSearch)) return false;
    if (appState.serverRegion === 'all') return true;
    const region = getRegionForServer(link);
    return region === appState.serverRegion;
}

function getRegionForServer(link) {
    const value = `${getDisplayLabel(link)} ${getProtocolHost(link)}`.toLowerCase();
    if (/tokyo|singapore|seoul|japan|asia|hong kong|india/.test(value)) return 'asia';
    if (/new york|los angeles|chicago|canada|america|us |usa|miami/.test(value)) return 'america';
    return 'europe';
}

function renderExternalConfigs() {
    const list = document.getElementById('external-list');
    list.innerHTML = '';

    if (appState.externalConfigs.length === 0) {
        list.innerHTML = '<div class="empty-state">Нет доступных серверов</div>';
        return;
    }

    appState.externalConfigs.forEach(item => {
        const link = item.link;
        const ping = item.latency;
        const isSelected = (link.trim() === appState.selectedConfig.trim());

        const stale = item.verifiedAt && Date.now() - Date.parse(item.verifiedAt) >= 15 * 60 * 1000;
        const card = createServerCard(link, isSelected, stale ? undefined : ping, false, false, stale ? 'Проверка устарела' : item.verificationStatus);
        list.appendChild(card);
    });
}

function createServerCard(link, isSelected, ping, loading, showDelete = true, verificationStatus = '') {
    const card = document.createElement('div');
    card.className = 'server-card' + (isSelected ? ' selected' : '');
    card.dataset.link = link;
    
    let startX = 0;
    let startY = 0;

    card.addEventListener('pointerdown', (e) => {
        startX = e.clientX;
        startY = e.clientY;
    });

    card.addEventListener('click', (e) => {
        // Prevent click when deleting
        if (e.target.closest('.btn-delete-server')) return;
        
        // Ignore click if the user was dragging/scrolling (moved more than 8 pixels)
        const dist = Math.sqrt(Math.pow(e.clientX - startX, 2) + Math.pow(e.clientY - startY, 2));
        if (dist > 8) return;
        
        const isCurrent = (link.trim() === appState.selectedConfig.trim());
        if (isCurrent && (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING')) {
            return; // Already connected/connecting to this server, do nothing
        }

        sendToHost('selectConfig', { link });
        if (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING') {
            sendToHost('disconnect');
            setTimeout(() => {
                sendToHost('connect');
            }, 600);
        } else {
            sendToHost('connect');
        }
    });

    // Server Icon SVG
    const iconDiv = document.createElement('div');
    iconDiv.className = 'server-icon';
    iconDiv.innerHTML = `
        <svg viewBox="0 0 24 24" width="20" height="20">
            <path fill="currentColor" d="M19,15c-1.66,0-3-1.34-3-3s1.34-3,3-3s3,1.34,3,3S20.66,15,19,15z M12,11c-0.55,0-1,0.45-1,1s0.45,1,1,1s1-0.45,1-1 S12.55,11,12,11z M5,12c0-0.55-0.45-1-1-1s-1,0.45-1,1s0.45,1,1,1S5,12.55,5,12z M12,2C6.48,2,2,6.48,2,12s4.48,10,10,10 s10-4.48,10-10S17.52,2,12,2z M12,20c-4.41,0-8-3.59-8-8s3.59-8,8-8s8,3.59,8,8S16.41,20,12,20z"/>
        </svg>
    `;
    card.appendChild(iconDiv);

    // Details
    const detailsDiv = document.createElement('div');
    detailsDiv.className = 'server-info';
    
    const nameSpan = document.createElement('span');
    nameSpan.className = 'server-name';
    nameSpan.innerText = getDisplayLabel(link);
    detailsDiv.appendChild(nameSpan);

    const metaSpan = document.createElement('span');
    metaSpan.className = 'server-meta';
    metaSpan.innerText = getProtocolHost(link) + (verificationStatus ? ' · ' + verificationStatus : ' · Не проверен');
    detailsDiv.appendChild(metaSpan);
    card.appendChild(detailsDiv);

    // Ping area
    const pingArea = document.createElement('div');
    pingArea.className = 'server-ping-area';

    if (loading) {
        const spinner = document.createElement('div');
        spinner.className = 'ping-loading-spinner';
        pingArea.appendChild(spinner);
    } else if (ping !== undefined) {
        const badge = document.createElement('span');
        if (ping < 0) {
            badge.className = 'ping-badge high';
            badge.innerText = 'Нет подтверждения';
        } else {
            badge.className = 'ping-badge' + (ping > 300 ? ' high' : (ping > 150 ? ' medium' : ''));
            badge.innerText = `HTTPS ${ping} ms`;
            if (verificationStatus === 'Частичная доступность') badge.className = 'ping-badge medium';
        }
        pingArea.appendChild(badge);
    } else {
        // Simple clickable text to measure ping on click
        const pingBtn = document.createElement('span');
        pingBtn.className = 'text-link-btn';
        pingBtn.style.fontSize = '11px';
        pingBtn.innerText = 'Проверить';
        pingBtn.addEventListener('click', (e) => {
            e.stopPropagation();
            sendToHost('checkServerPing', { link });
        });
        pingArea.appendChild(pingBtn);
    }
    card.appendChild(pingArea);

    // Action buttons area
    const actionsDiv = document.createElement('div');
    actionsDiv.className = 'server-actions';
    actionsDiv.style.display = 'flex';
    actionsDiv.style.gap = '4px';
    actionsDiv.style.alignItems = 'center';

    // Copy/Share button
    const copyBtn = document.createElement('button');
    copyBtn.className = 'btn-delete-server';
    copyBtn.title = 'Копировать ссылку';
    copyBtn.innerHTML = `
        <svg viewBox="0 0 24 24" width="16" height="16">
            <path fill="currentColor" d="M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z"/>
        </svg>
    `;
    copyBtn.addEventListener('click', (e) => {
        e.stopPropagation();
        sendToHost('copyToClipboard', { text: link });
    });
    actionsDiv.appendChild(copyBtn);

    // Delete Button
    if (showDelete) {
        const delBtn = document.createElement('button');
        delBtn.className = 'btn-delete-server';
        delBtn.title = 'Удалить сервер';
        delBtn.innerHTML = `
            <svg viewBox="0 0 24 24" width="16" height="16">
                <path fill="currentColor" d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/>
            </svg>
        `;
        delBtn.addEventListener('click', (e) => {
            e.stopPropagation();
            if (confirm("Удалить этот сервер из списка?")) {
                sendToHost('deleteConfig', { link });
            }
        });
        actionsDiv.appendChild(delBtn);
    }

    card.appendChild(actionsDiv);
    return card;
}

function updateServerPingBadge(link, latency, loading) {
    const list = document.getElementById('servers-list');
    if (!list) return;
    const card = Array.from(list.querySelectorAll('.server-card')).find(el => el.dataset.link === link);
    if (!card) {
        renderServersList();
        return;
    }
    const verificationStatus = appState.verificationStatuses[link] || '';
    const metaSpan = card.querySelector('.server-meta');
    if (metaSpan) {
        metaSpan.innerText = getProtocolHost(link) + (verificationStatus ? ' · ' + verificationStatus : ' · Не проверен');
    }
    const pingArea = card.querySelector('.server-ping-area');
    if (!pingArea) return;
    pingArea.innerHTML = '';
    if (loading) {
        const spinner = document.createElement('div');
        spinner.className = 'ping-loading-spinner';
        pingArea.appendChild(spinner);
    } else if (latency !== undefined && latency !== null) {
        const badge = document.createElement('span');
        if (latency < 0) {
            badge.className = 'ping-badge high';
            badge.innerText = 'Нет подтверждения';
        } else {
            badge.className = 'ping-badge' + (latency > 300 ? ' high' : (latency > 150 ? ' medium' : ''));
            badge.innerText = `HTTPS ${latency} ms`;
            if (verificationStatus === 'Частичная доступность') badge.className = 'ping-badge medium';
        }
        pingArea.appendChild(badge);
    } else {
        const pingBtn = document.createElement('span');
        pingBtn.className = 'text-link-btn';
        pingBtn.style.fontSize = '11px';
        pingBtn.innerText = 'Проверить';
        pingBtn.addEventListener('click', (e) => {
            e.stopPropagation();
            sendToHost('checkServerPing', { link });
        });
        pingArea.appendChild(pingBtn);
    }
}

// --- LOGS MANAGEMENT ---
function appendLogLine(line) {
    appState.logs.push(line);
    if (appState.logs.length > 500) {
        appState.logs.shift();
    }

    const view = document.getElementById('logs-view');
    const emptyLog = view.querySelector('.empty');
    if (emptyLog) emptyLog.remove();

    const lineDiv = document.createElement('div');
    lineDiv.className = 'log-line';
    lineDiv.innerText = line;
    view.appendChild(lineDiv);

    // Remove excess DOM nodes to match array limit
    while (view.children.length > 500) {
        view.removeChild(view.firstChild);
    }

    view.scrollTop = view.scrollHeight;
}

function renderAllLogs() {
    const view = document.getElementById('logs-view');
    view.innerHTML = '';

    if (appState.logs.length === 0) {
        view.innerHTML = '<div class="log-line empty">Логи отсутствуют</div>';
        return;
    }

    appState.logs.forEach(line => {
        const lineDiv = document.createElement('div');
        lineDiv.className = 'log-line';
        lineDiv.innerText = line;
        view.appendChild(lineDiv);
    });
    view.scrollTop = view.scrollHeight;
}

// --- FORMATTER UTILS ---
function getDisplayLabel(link) {
    try {
        if (link.startsWith("vmess://")) {
            const raw = link.replace("vmess://", "");
            const jsonStr = atob(raw);
            const data = JSON.parse(jsonStr);
            return data.ps || data.add || "VMess Server";
        }
        
        const hashIdx = link.indexOf('#');
        if (hashIdx !== -1) {
            return decodeURIComponent(link.substring(hashIdx + 1));
        }

        if (link.startsWith("mieru://") || link.startsWith("mierus://")) {
            try {
                const normalized = link.replace("mierus://", "http://").replace("mieru://", "http://");
                const url = new URL(normalized);
                return url.hostname;
            } catch (e2) {
                return "Mieru Server";
            }
        }

        const url = new URL(link.replace("naive+", ""));
        return url.hostname;
    } catch (e) {
        return "VPN Server";
    }
}

function getProtocolHost(link) {
    try {
        if (link.startsWith("vmess://")) {
            const raw = link.replace("vmess://", "");
            const jsonStr = atob(raw);
            const data = JSON.parse(jsonStr);
            return `vmess | ${data.add}:${data.port}`;
        }

        if (link.startsWith("mieru://") || link.startsWith("mierus://")) {
            let host = "unknown";
            try {
                const normalized = link.replace("mierus://", "http://").replace("mieru://", "http://");
                const url = new URL(normalized);
                host = url.hostname;
                const port = url.port || 443;
                return `mieru | ${host}:${port}`;
            } catch (e2) {
                return `mieru | ${host}`;
            }
        }

        let protocol = "vless";

        if (link.startsWith("vless://")) protocol = "vless";
        else if (link.startsWith("naive+https://")) protocol = "naive";
        else if (link.startsWith("hysteria2://") || link.startsWith("hy2://")) protocol = "hysteria2";

        const cleanLink = link.replace("naive+", "");
        const url = new URL(cleanLink);
        return `${protocol} | ${url.hostname}:${url.port || 443}`;
    } catch (e) {
        return "Unknown Server";
    }
}

function formatBytes(bytes) {
    if (bytes === 0) return '0 B';
    const k = 1024;
    const sizes = ['B', 'KB', 'MB', 'GB', 'TB'];
    const i = Math.floor(Math.log(bytes) / Math.log(k));
    return parseFloat((bytes / Math.pow(k, i)).toFixed(2)) + ' ' + sizes[i];
}

function formatSpeed(bytesPerSec) {
    return formatBytes(bytesPerSec) + '/s';
}

function formatDuration(sec) {
    const hrs = Math.floor(sec / 3600).toString().padStart(2, '0');
    const mins = Math.floor((sec % 3600) / 60).toString().padStart(2, '0');
    const secs = (sec % 60).toString().padStart(2, '0');
    return `${hrs}:${mins}:${secs}`;
}

function getFlagEmoji(countryCode) {
    if (!countryCode || countryCode.length !== 2) return '🌐';
    const codePoints = countryCode
        .toUpperCase()
        .split('')
        .map(char =>  127397 + char.charCodeAt(0));
    try {
        return String.fromCodePoint(...codePoints);
    } catch (e) {
        return '🌐';
    }
}

// --- TOAST NOTIFICATIONS ---
function showToast(message, durationMs = 3000) {
    const container = document.getElementById('toast-container');
    if (!container) return;

    const toast = document.createElement('div');
    toast.className = 'toast';
    toast.innerText = message;
    container.appendChild(toast);

    // Trigger enter animation
    requestAnimationFrame(() => toast.classList.add('show'));

    setTimeout(() => {
        toast.classList.remove('show');
        toast.classList.add('hide');
        toast.addEventListener('transitionend', () => toast.remove());
    }, durationMs);
}
