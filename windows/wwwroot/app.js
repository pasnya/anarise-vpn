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
    speeds: {},
    testingSpeed: null,
    pingChecked: {},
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
    favorites: new Set(),
    samples: {},
    favoritesOnly: false,
    availableOnly: false,
    sort: 'default',
    protocol: '',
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
        option.textContent = t(choice.label);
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
        empty.textContent = t('Пока правил нет.');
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
        title.textContent = `${t(choice?.label) || matcher} — ${t(GEO_ACTION_LABELS[action]) || action || t('действие не задано')}`;
        const code = document.createElement('code');
        code.textContent = entry.line;
        summary.append(title, code);
        const remove = document.createElement('button');
        remove.type = 'button';
        remove.className = 'geo-rule-remove';
        remove.title = t('Удалить правило');
        remove.setAttribute('aria-label', t('Удалить правило'));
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
        showToast(t('Для этой категории правило уже добавлено'));
        return;
    }
    if (existing.filter(line => !line.startsWith('#')).length >= 32) {
        showToast(t('Можно добавить не более 32 правил'));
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

const themeNames = {light:'Светлая', dark:'Тёмная', system:'Как в системе'};
const systemTheme = window.matchMedia('(prefers-color-scheme: dark)');
function applyTheme(theme) {
    const choice = themeNames[theme] ? theme : 'light';
    document.getElementById('theme-choice').value = choice;
    document.documentElement.dataset.theme = choice === 'system' ?
        (systemTheme.matches ? 'dark' : 'light') : choice;
}
systemTheme.addEventListener('change', () => applyTheme(appState.settings.theme));

function previewSettings(profile) {
    const flag = value => value ? t('вкл') : t('выкл');
    const rows = [
        t('Тема · ') + t(themeNames[profile.theme]),
        t('Блокировка без VPN · ') + flag(profile.killSwitch),
        t('Автостарт · ') + flag(profile.autostart),
        t('Автопереподключение · ') + flag(profile.autoreconnect)
    ];
    const d = profile.desktop;
    if (d) {
        rows.push(t('Режим · ') + (d.mode === 'tun' ? 'TUN' : t('Системный прокси')),
            'SOCKS5 · ' + d.socksPort + '    HTTP · ' + d.httpPort,
            t('Защита прокси · ') + flag(d.proxyAuthEnabled), t('Обход LAN · ') + flag(d.bypassLan));
        if (d.minimizeToTray != null && !document.getElementById('chk-minimize-to-tray').closest('.setting-card').classList.contains('hidden'))
            rows.push(t('Сворачивать в трей · ') + flag(d.minimizeToTray));
    }
    rows.push(t('Геомаршрутизация'), profile.geoRoutingRules || t('Без правил'));
    document.getElementById('settings-values').textContent = rows.join('\n');
    document.getElementById('settings-preview').showModal();
}

function handleHostMessage(msg) {
    console.log("Received from host:", msg);
    switch (msg.action) {
        case 'updateState':
            updateVpnState(msg.state, msg.reason);
            if (msg.progress) document.getElementById('zen-status-subline').textContent = hostText(msg.progress);
            break;
        case 'updateStats':
            updateTrafficStats(msg);
            break;
        case 'updateExitIp':
            updateExitIpCard(msg.exitIp);
            break;
        case 'subscriptions':
            appState.feeds = msg.feeds;
            renderSubscriptions(msg.feeds);
            break;
        case 'cleanupPreview': {
            const title = msg.duplicates ? t('Дубликаты') : t('Недоступные серверы');
            serverMenu(title, msg.links.length ? t('Удалить из истории? Серверы подписок могут вернуться при обновлении.') :
                t('Подходящих серверов нет'), msg.links.length ? [[t('Удалить · ') + msg.links.length, () => sendToHost('confirmCleanup')]] : [], msg.links, () => sendToHost('cancelCleanup'));
            break;
        }
        case 'speedResult':
            appState.testingSpeed = null;
            if (msg.mbps > 0) {
                appState.speeds[msg.link] = msg.mbps;

            } else {
                delete appState.speeds[msg.link];
                showToast(probeHint(msg.error) || t('Не удалось измерить скорость'));
            }
            renderLists();
            break;
        case 'library':
            appState.favorites = new Set(msg.favorites);
            appState.samples = { ...appState.samples, ...msg.samples };
            renderLists();
            break;
        case 'quality':
            appState.samples[msg.link] = msg.sample;
            renderLists();
            break;
        case 'updateHistory':
            sendToHost('getLibrary');
            appState.configHistory = msg.history || [];
            renderServersList();
            if (appState.configHistory.length === 0 && !appState.favoritesOnly) {
                activateTab('tab-external');
            }
            break;
        case 'updateSelectedConfig':
            appState.selectedConfig = msg.link || '';
            updateActiveServerDisplay();
            break;
        case 'updatePing':
            appState.pingChecked[msg.link] = Date.now();
            appState.pingResults[msg.link] = msg.latency;
            appState.verificationStatuses[msg.link] = msg.verificationStatus || '';
            appState.pingLoading[msg.link] = false;
            renderLists();
            break;
        case 'updatePingLoading':
            appState.pingLoading[msg.link] = msg.loading;
            renderLists();
            break;
        case 'updateExternalConfigs':
            appState.externalConfigs = msg.configs || [];
            if (msg.checkedAt) appState.externalCheckedAt = Date.parse(msg.checkedAt);
            renderLists();
            break;
        case 'updateExternalStatus':
            document.getElementById('external-status').innerText = hostText(appState.scanStatus = msg.statusText);
            break;
        case 'updateExternalScanning': {
            const cancelBtn = document.getElementById('btn-cancel-external');
            const refreshBtn = document.getElementById('btn-refresh-external');
            if (cancelBtn) {
                cancelBtn.classList.toggle('hidden', !msg.scanning);
            }
            if (refreshBtn) {
                refreshBtn.disabled = !!msg.scanning;
            }
            for (const id of ['input-custom-list-url', 'btn-check-custom-url', 'btn-check-custom-file']) {
                const el = document.getElementById(id);
                if (el) el.disabled = !!msg.scanning;
            }
            setExternalScanHint(!!msg.scanning);
            break;
        }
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
        case 'settingsPreview':
            previewSettings(msg.profile);
            break;
        case 'updateSettings':
            if (msg.settings.theme) applyTheme(msg.settings.theme);
            if ('autostart' in msg.settings) {
                document.getElementById('chk-minimize-to-tray').closest('.setting-card')
                    .classList.toggle('hidden', !('minimizeToTray' in msg.settings));
            }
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
            updateInstallStatus(hostText(msg.message) || t('Подготовка обновления…'), true);
            break;
        case 'updateInstallFailed':
            updateInstallStatus(hostText(msg.message) || t('Не удалось установить обновление. Попробуйте ещё раз.'), false, true);
            break;
        case 'updateInstallStarting':
            updateInstallStatus(hostText(msg.message) || t('Приложение перезапустится после установки.'), true);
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
    setupLanguage();
    document.querySelectorAll('[data-settings]').forEach(button => {
        button.onclick = () => showSettingsSection(button.dataset.settings);
    });
    document.getElementById('back-home').onclick = () => setMainView('dashboard');
    document.getElementById('error-logs').onclick = () => {
        switchScreen('settings');
        showSettingsSection('advanced');
        const logs = document.getElementById('diagnostics');
        logs.open = true;
        logs.scrollIntoView({block:'start'});
        document.getElementById('logs-view').scrollTop = document.getElementById('logs-view').scrollHeight;
    };
    document.getElementById('theme-choice').onchange = e => {
        appState.settings.theme = e.target.value;
        applyTheme(e.target.value);
        sendToHost('setTheme', {theme:e.target.value});
    };
    const preview = document.getElementById('settings-preview');
    document.getElementById('import-settings').onclick = () => {
        if (['CONNECTED','CONNECTING'].includes(appState.vpnState)) return showToast(t('Перед импортом отключите VPN'));
        sendToHost('importSettings');
    };
    document.getElementById('export-settings').onclick = () => sendToHost('exportSettings');
    document.getElementById('apply-settings').onclick = () => { preview.close(); sendToHost('applySettings'); };
    document.getElementById('cancel-settings').onclick = () => { preview.close(); sendToHost('cancelSettings'); };
    preview.oncancel = () => sendToHost('cancelSettings');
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

    document.getElementById('favorites-only').addEventListener('click', e => {
        appState.favoritesOnly = !appState.favoritesOnly;
        e.currentTarget.setAttribute('aria-pressed', String(appState.favoritesOnly));
        if (appState.favoritesOnly) activateTab('tab-servers');
        renderLists();
    });
    document.getElementById('server-sort').onchange = e => { appState.sort = e.target.value; renderLists(); };
    document.getElementById('server-protocol').onchange = e => { appState.protocol = e.target.value; renderLists(); };
    document.getElementById('available-only').onchange = e => { appState.availableOnly = e.target.checked; renderLists(); };
    document.getElementById('server-search-input').addEventListener('input', (e) => {
        appState.serverSearch = e.target.value.trim().toLowerCase();
        renderLists();
    });
    document.querySelectorAll('.region-filter').forEach(btn => {
        btn.addEventListener('click', () => {
            appState.serverRegion = btn.dataset.region;
            document.querySelectorAll('.region-filter').forEach(item => item.classList.remove('active'));
            btn.classList.add('active');
            renderLists();
        });
    });

    // Action buttons
    document.getElementById('btn-paste').addEventListener('click', () => sendToHost('pasteFromClipboard'));
    document.getElementById('btn-import-sub').addEventListener('click', openImportDialog);
    const cardActiveServer = document.getElementById('card-active-server');
    cardActiveServer.onclick = () => {
        setMainView('servers');
        activateTab('tab-servers');
    };
    cardActiveServer.onkeydown = e => {
        if (e.key === 'Enter' || e.key === ' ') {
            e.preventDefault();
            cardActiveServer.click();
        }
    };
    document.getElementById('btn-smart').addEventListener('click', () => {
        if (appState.configHistory.length) sendToHost('smartConnect');
        else document.getElementById('card-active-server').click();
    });
    document.getElementById('btn-connect').addEventListener('click', toggleConnection);

    // Refresh buttons
    document.getElementById('cleanup').onclick = () => serverMenu(t('Очистка истории'),
        t('Выбранный сервер и избранное останутся. Для удаления недоступных нужны две неудачные проверки сети за 15 минут.'),
        [[t('Дубликаты'), () => sendToHost('findDuplicates')], [t('Недоступные серверы'), () => sendToHost('findUnavailable')]]);
    document.getElementById('btn-refresh-pings').addEventListener('click', () => {
        if (!appState.favoritesOnly) sendToHost('checkAllPings');
        else appState.favorites.forEach(link => sendToHost('checkServerPing', {link}));
    });
    document.getElementById('btn-refresh-external').addEventListener('click', () => requestExternalRefresh(true));
    const customUrlInput = document.getElementById('input-custom-list-url');
    const customUrlBtn = document.getElementById('btn-check-custom-url');
    const customFileBtn = document.getElementById('btn-check-custom-file');
    const customFileInput = document.getElementById('input-custom-list-file');
    if (customUrlBtn && customUrlInput) {
        const submitCustomUrl = () => {
            const url = customUrlInput.value.trim();
            if (!/^https?:\/\//i.test(url)) {
                showToast(t('Введите HTTP или HTTPS ссылку'));
                return;
            }
            sendToHost('checkCustomExternalList', { url });
        };
        customUrlBtn.addEventListener('click', submitCustomUrl);
        customUrlInput.addEventListener('keydown', (e) => {
            if (e.key === 'Enter') submitCustomUrl();
        });
    }
    if (customFileBtn && customFileInput) {
        customFileBtn.addEventListener('click', () => {
            customFileInput.value = '';
            customFileInput.click();
        });
        customFileInput.addEventListener('change', async () => {
            const file = customFileInput.files && customFileInput.files[0];
            if (!file) return;
            if (file.size > 4 * 1024 * 1024) {
                showToast(t('Размер списка превышает 4 МиБ.'));
                return;
            }
            const content = await file.text();
            sendToHost('checkCustomExternalList', { content, name: file.name });
        });
    }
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
            sendToHost('importSubscription', { url, enabled: document.getElementById('sub-auto').checked });
            dialogInput.value = '';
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
    document.getElementById('mode-proxy-only')?.addEventListener('click', () => selectConnectionMode('proxyOnly'));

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
function showSettingsSection(section) {
    document.querySelectorAll('[data-settings]').forEach(button => {
        button.setAttribute('aria-pressed', String(button.dataset.settings === section));
    });
    document.getElementById('basic-settings').classList.toggle('hidden', section !== 'basic');
    document.getElementById('advanced-settings').classList.toggle('hidden', section !== 'advanced');
    if (section === 'basic') document.getElementById('diagnostics').open = false;
    screens.settings.scrollTop = 0;
}

function switchScreen(screenName) {
    if (screenName === 'settings') showSettingsSection('basic');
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
    mainScreen.scrollTop = 0;
    document.querySelectorAll('[data-nav-view]').forEach(item =>
        item.classList.toggle('active', item.dataset.navView === viewName));
    mainScreen.classList.remove('view-dashboard', 'view-servers');
    if (viewName === 'servers') {
        mainScreen.classList.add('view-servers');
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

    document.getElementById(tabId).prepend(document.querySelector('.explorer-toolbar'));
    if (tabId === 'tab-external') {
        appState.favoritesOnly = false;
        document.getElementById('favorites-only').setAttribute('aria-pressed', 'false');
    }
    renderLists();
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
    for (const [link, time] of Object.entries(appState.pingChecked)) {
        if (Date.now() - time < 15 * 60 * 1000) continue;
        delete appState.pingChecked[link];
        delete appState.pingResults[link];
        appState.verificationStatuses[link] = 'Проверка устарела';
    }
    renderLists();
    if (document.getElementById('tab-external')?.classList.contains('active')) {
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
function renderSubscriptions(feeds) {
    const list = document.getElementById('subscription-list');
    list.replaceChildren();
    for (const [index, feed] of feeds.entries()) {
        const row = document.createElement('div');
        const text = document.createElement('div');
        text.textContent = (index + 1) + '. ' + feed.host + ' · ' + feed.count + t(' серверов · ') +
            new Date(feed.updated).toLocaleString(language) + (feed.failed ? t(' · Ошибка обновления') : '');
        row.appendChild(text);
        for (const [label,action] of [[t('Обновить'),'refreshSubscription'],
            [feed.enabled ? t('Авто: вкл') : t('Авто: выкл'),'toggleSubscription'], [t('Удалить'),'forgetSubscription']]) {
            const button = document.createElement('button');
            button.className = 'text-link-btn';
            button.textContent = label;
            button.onclick = () => sendToHost(action, {id:feed.id});
            row.appendChild(button);
        }
        list.appendChild(row);
    }
}

function openImportDialog() {
    const dialog = document.getElementById('dialog-overlay-import') || document.getElementById('dialog-import');
    document.getElementById('sub-auto').checked = true;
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
        document.getElementById('update-dialog-text').innerText = language === "en" ? `Version v${version} is available. Download and install now?` : `Доступна новая версия приложения: v${version}. Скачать и установить её сейчас?`;
        updateInstallStatus(document.getElementById('update-dialog-text').innerText, false);
        
        const downloadBtn = document.getElementById('btn-update-download');
        const newDownloadBtn = downloadBtn.cloneNode(true);
        downloadBtn.parentNode.replaceChild(newDownloadBtn, downloadBtn);
        
        newDownloadBtn.addEventListener('click', () => {
            newDownloadBtn.disabled = true;
            newDownloadBtn.innerText = t('Подготовка…');
            updateInstallStatus(t('Подключение к серверу обновлений…'), true);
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
        button.innerText = inProgress ? t('Установка…') : allowRetry ? t('Повторить') : t('Скачать и установить');
    }
    const cancelButton = document.getElementById('btn-update-cancel');
    if (cancelButton) cancelButton.disabled = inProgress;
}

// --- CONNECTION MANAGER ---
function toggleConnection() {
    if (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING') {
        sendToHost('disconnect');
    } else if (appState.vpnState === 'DISCONNECTED' || appState.vpnState === 'ERROR') {
        if (!appState.selectedConfig) {
            document.getElementById('card-active-server').click();
            return;
        }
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

function updateVpnState(state, reason) {
    appState.reason = reason;
    appState.vpnState = state;
    document.getElementById('error-logs').classList.toggle('hidden', state !== 'ERROR');
    screens.main.classList.toggle('online', state === 'CONNECTED');
    document.getElementById('btn-smart').disabled = state === 'CONNECTED' || state === 'CONNECTING';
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
            if (label) label.innerText = t('Отключено');
            if (headline) headline.innerText = t('Отключено');
            if (subline) subline.innerText = t('Интернет работает напрямую');
            setConnectBtnText(t('Подключиться'));
            if (btn) btn.className = 'connect-btn';
            hideStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = t('Соединение выключено');
            if (sidebarSubtitle) sidebarSubtitle.innerText = t('Интернет работает напрямую');
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot';
            break;
        case 'CONNECTING':
            if (label) label.innerText = t('Подключение...');
            if (headline) headline.innerText = t('Подключаемся...');
            if (subline) subline.innerText = t('Устанавливаем туннель');
            setConnectBtnText(t('Прервать'));
            if (btn) btn.className = 'connect-btn connecting';
            if (sidebarTitle) sidebarTitle.innerText = t('Подключаемся');
            if (sidebarSubtitle) sidebarSubtitle.innerText = t('Устанавливаем соединение');
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot connecting';
            break;
        case 'CONNECTED':
            if (label) label.innerText = t('Подключено');
            if (headline) headline.innerText = t('Подключено');
            if (subline) subline.innerText = '';
            setConnectBtnText(t('Отключить'));
            if (btn) btn.className = 'connect-btn connected';
            showStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = t('Соединение включено');
            if (sidebarSubtitle) sidebarSubtitle.innerText = t('Туннель работает');
            if (sidebarDot) sidebarDot.className = 'sidebar-status-dot connected';
            break;
        case 'ERROR':
            if (label) label.innerText = t('Ошибка');
            if (headline) headline.innerText = t('Не удалось подключиться');
            if (subline) subline.innerText = t(({
                ports: 'Закройте другие прокси или смените порты в настройках.',
                config: 'Ссылка повреждена. Импортируйте её заново.',
                rules: 'Проверьте правила маршрутизации в настройках.',
                module: 'Обновите приложение и перезапустите его.',
                dns: 'Адрес не найден. Проверьте интернет и ссылку.',
                tunnel: 'Закройте другие VPN и проверьте разрешения.'
            })[reason] || 'Проверьте интернет или смените сервер');
            setConnectBtnText(t('Подключиться'));
            if (btn) btn.className = 'connect-btn error';
            hideStatsContainerDetails();
            if (sidebarTitle) sidebarTitle.innerText = t('Не удалось подключиться');
            if (sidebarSubtitle) sidebarSubtitle.innerText = t('Откройте диагностику');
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
    if (appState.selectedConfig) {
        const text = getDisplayLabel(appState.selectedConfig);
        if (label) label.innerText = text;
    } else {
        if (label) label.innerText = t('Сервер не выбран');
    }
    // Re-render server list to highlight active configuration
    renderServersList();
}

// --- EXIT IP CARD ---
function updateExitIpCard(info) {
    const card = document.getElementById('exit-ip-card');
    if (info && appState.vpnState === 'CONNECTED') {
        card.classList.remove('hidden');
        document.getElementById('exit-ip-addr').innerText = info.ip || t('IP не определён');
        
        const flag = getFlagEmoji(info.countryCode);
        document.getElementById('exit-ip-flag').innerText = flag;
        
        let locText = info.country || t('Страна не определена');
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
    const versionEl = document.getElementById('app-version');
    if (versionEl && appState.settings.appVersion) {
        versionEl.textContent = 'v' + appState.settings.appVersion;
    }
    updateGeoRuleChoices();
    renderGeoRulesList();
    updateConnectionModeUi();
}

function selectConnectionMode(mode) {
    if (appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING') {
        showToast(t('Отключите VPN, чтобы сменить режим'));
        return;
    }
    if (mode !== 'tun' && mode !== 'systemProxy' && mode !== 'proxyOnly') return;
    const vpnMode = mode === 'tun';
    const systemProxy = mode === 'systemProxy';
    if (appState.settings.vpnMode === vpnMode && appState.settings.systemProxy === systemProxy) return;

    appState.settings.vpnMode = vpnMode;
    appState.settings.systemProxy = systemProxy;
    updateConnectionModeUi();
    sendToHost('setConnectionMode', { mode });
}

function updateConnectionModeUi() {
    const tunButton = document.getElementById('mode-tun');
    const proxyButton = document.getElementById('mode-system-proxy');
    const proxyOnlyButton = document.getElementById('mode-proxy-only');
    const note = document.getElementById('connection-mode-note');
    if (!tunButton || !proxyButton) return;

    const busy = appState.vpnState === 'CONNECTED' || appState.vpnState === 'CONNECTING';
    const tunSelected = appState.settings.vpnMode === true;
    const systemProxySelected = !tunSelected && appState.settings.systemProxy !== false;
    const proxyOnlySelected = !tunSelected && !systemProxySelected;
    document.getElementById('active-mode').textContent = tunSelected
        ? 'TUN'
        : (proxyOnlySelected ? t('Только прокси') : t('Системный прокси'));
    tunButton.setAttribute('aria-pressed', String(tunSelected));
    proxyButton.setAttribute('aria-pressed', String(systemProxySelected));
    if (proxyOnlyButton) proxyOnlyButton.setAttribute('aria-pressed', String(proxyOnlySelected));
    tunButton.disabled = busy;
    proxyButton.disabled = busy;
    if (proxyOnlyButton) proxyOnlyButton.disabled = busy;
    if (note) note.innerText = busy
        ? t('Отключите VPN, чтобы сменить режим')
        : t('Выбор применяется при следующем подключении');
}

// --- RENDER LISTS ---
function rating(link, ping) {
    const sample = appState.samples[link];
    const total = sample ? sample.Success + sample.Failure : 0;
    if (total) return { score: Math.round(100 * sample.Success / total), total };
    return ping >= 0 ? { score: 100, total: 1 } : { score: -1, total: 0 };
}

function protocolOf(link) {
    const scheme = link.split(':', 1)[0].toLowerCase();
    return ({ hy2:'hysteria2', mierus:'mieru', 'naive+https':'naive', 'naive+quic':'naive' })[scheme] || scheme;
}

function selectRows(rows) {
    const result = rows.filter(({link, ping}) => {
        if (appState.availableOnly && !(ping >= 0)) return false;
        if (appState.protocol && protocolOf(link) !== appState.protocol.toLowerCase()) return false;
        if (appState.serverSearch && ![getDisplayLabel(link), getProtocolHost(link)].join(' ').toLowerCase().includes(appState.serverSearch)) return false;
        return appState.serverRegion === 'all' || getRegionForServer(link) === appState.serverRegion;
    });
    const latency = row => row.ping >= 0 ? row.ping : Infinity;
    if (appState.sort === 'name') result.sort((a,b) => getDisplayLabel(a.link).localeCompare(getDisplayLabel(b.link), 'ru'));
    if (appState.sort === 'speed') result.sort((a,b) => (appState.speeds[b.link] || 0) - (appState.speeds[a.link] || 0));
    if (appState.sort === 'ping') result.sort((a,b) => latency(a) - latency(b));
    if (appState.sort === 'quality') result.sort((a,b) => {
        const x = rating(a.link,a.ping), y = rating(b.link,b.ping);
        return y.score - x.score || y.total - x.total || latency(a) - latency(b);
    });
    return result;
}

function renderLists() {
    renderServersList();
    renderExternalConfigs();
}

function renderServersList() {
    const list = document.getElementById('servers-list');
    list.replaceChildren();
    const links = appState.favoritesOnly ? [...appState.favorites] : appState.configHistory;
    const external = new Map(appState.externalConfigs.filter(item => !item.verifiedAt ||
        Date.now() - Date.parse(item.verifiedAt) < 15 * 60 * 1000).map(item => [item.link, item]));
    const rows = selectRows(links.map(link => ({link, ping: appState.pingResults[link] ?? external.get(link)?.latency})));
    document.getElementById('server-count').innerText = rows.length;
    document.querySelector('#tab-servers h3').textContent = (appState.favoritesOnly ? t('Избранное') : t('Ваши серверы')) + ' · ' + rows.length;
    if (!rows.length) {
        list.innerHTML = '<div class="empty-state"></div>';
        list.firstChild.textContent = links.length ? t('По фильтру серверы не найдены') :
            appState.favoritesOnly ? t('Нажмите ☆ рядом с сервером, чтобы сохранить его') : t('Список серверов пуст');
    }
    for (const {link, ping} of rows) {
        list.appendChild(createServerCard(link, link === appState.selectedConfig, ping,
            !!appState.pingLoading[link], !appState.favoritesOnly, appState.verificationStatuses[link] || external.get(link)?.verificationStatus));
    }
}

function getRegionForServer(link) {
    const value = `${getDisplayLabel(link)} ${getProtocolHost(link)}`.toLowerCase();
    if (/tokyo|singapore|seoul|japan|asia|hong kong|india|токио|сингапур|сеул|япони|инди|гонконг/.test(value)) return 'asia';
    if (/new york|los angeles|chicago|canada|america|usa|miami|сша|канад|америк|нью-йорк/.test(value)) return 'america';
    if (/amsterdam|frankfurt|germany|london|paris|europe|netherlands|finland|sweden|poland|германи|нидерланд|франци|финлянди|польш|европ|амстердам|лондон|париж/.test(value)) return 'europe';
    return 'unknown';
}

const EXTERNAL_SCAN_TIPS = [
    'Обычный пинг показывает почти все публичные серверы рабочими, но при реальном подключении многие не открывают ни одного сайта. Поэтому здесь каждый сервер проходит настоящую проверку трафика.',
    'Публичные списки быстро устаревают: часть адресов уже не отвечает, часть режется по дороге. Проверка запускает ядро и пробует загрузить тестовые страницы через туннель.',
    'Показываем только серверы, через которые действительно открываются сайты. Так проще сразу подключиться, а не перебирать десятки пустых карточек вручную.',
    'Проверка занимает время, потому что серверы тестируются реальными HTTPS-запросами. Как только найдутся рабочие, они появятся в списке сразу.',
    'Если ждать не хочется, нажмите «Стоп» и подключитесь к любому уже найденному серверу из списка.'
];
let externalScanTipTimer = null;
let externalScanTipIndex = 0;

function setExternalScanHint(scanning) {
    const hint = document.getElementById('external-scan-hint');
    const tip = document.getElementById('external-scan-tip');
    if (!hint || !tip) return;
    if (externalScanTipTimer) {
        clearInterval(externalScanTipTimer);
        externalScanTipTimer = null;
    }
    hint.classList.toggle('hidden', !scanning);
    if (!scanning) return;
    externalScanTipIndex = 0;
    tip.textContent = t(EXTERNAL_SCAN_TIPS[externalScanTipIndex]);
    externalScanTipTimer = setInterval(() => {
        externalScanTipIndex = (externalScanTipIndex + 1) % EXTERNAL_SCAN_TIPS.length;
        tip.textContent = t(EXTERNAL_SCAN_TIPS[externalScanTipIndex]);
    }, 7000);
}

function renderExternalConfigs() {
    const list = document.getElementById('external-list');
    list.innerHTML = '';

    if (appState.externalConfigs.length === 0) {
        list.innerHTML = '<div class="empty-state">' + t('Нет доступных серверов') + '</div>';
        return;
    }

    const rows = selectRows(appState.externalConfigs.map(item => {
        const stale = item.verifiedAt && Date.now() - Date.parse(item.verifiedAt) >= 15 * 60 * 1000;
        return { link: item.link, ping: appState.pingResults[item.link] ?? (stale ? undefined : item.latency),
            status: appState.verificationStatuses[item.link] || (stale ? t('Проверка устарела') : item.verificationStatus) };
    }));
    if (!rows.length) list.innerHTML = '<div class="empty-state">' + t('По фильтру серверы не найдены') + '</div>';
    for (const row of rows) {
        list.appendChild(createServerCard(row.link, row.link === appState.selectedConfig,
            row.ping, !!appState.pingLoading[row.link], false, row.status));
    }
}

const expandedServers = new Set();

function serverMenu(title, description, actions, rows = [], cancel = () => {}) {
    const menu = document.getElementById('server-menu');
    menu.replaceChildren();
    const add = (tag, text) => {
        const el = document.createElement(tag);
        el.textContent = text;
        menu.append(el);
        return el;
    };
    add('h3', title);
    add('p', description);
    if (rows.length) {
        const list = add('ol', '');
        for (const link of rows) {
            const item = document.createElement('li');
            item.textContent = getDisplayLabel(link);
            list.append(item);
        }
    }
    for (const [label, fn] of actions) {
        add('button', label).onclick = () => { menu.close(); fn(); };
    }
    menu.oncancel = cancel;
    add('button', t('Отмена')).onclick = () => { menu.close(); cancel(); };
    menu.showModal();
}

function probeHint(status) {
    return ({
        'Ошибка конфигурации': t('Ссылка повреждена. Импортируйте её заново.'),
        'Не установлен VPN-модуль': t('Не хватает файлов VPN. Переустановите приложение.'),
        'Ошибка запуска VPN-модуля': t('Не удалось запустить VPN. Закройте другие VPN и повторите попытку.'),
        'Проверка недоступна при активном VPN': t('Отключите VPN и повторите проверку.'),
        'Таймаут проверки': t('Сервер не ответил вовремя. Повторите проверку или смените сервер.'),
        'Трафик не подтверждён': t('Проверьте интернет и повторите проверку.'),
        'Неверный ответ тестового сайта': t('Проверочный сайт недоступен. Попробуйте позже.')
    })[status] || t(status);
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

        setMainView('dashboard');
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

    const star = document.createElement('button');
    const saved = appState.favorites.has(link);
    star.className = 'favorite';
    star.textContent = saved ? '★' : '☆';
    star.title = saved ? t('Убрать из избранного') : t('В избранное');
    star.setAttribute('aria-label', star.title);
    star.setAttribute('aria-pressed', String(saved));
    star.onclick = e => {
        e.stopPropagation();
        sendToHost('toggleFavorite', {link});
    };
    card.appendChild(star);

    // Details
    const detailsDiv = document.createElement('div');
    detailsDiv.className = 'server-info';
    
    const nameSpan = document.createElement('span');
    nameSpan.className = 'server-name';
    nameSpan.innerText = getDisplayLabel(link);
    detailsDiv.appendChild(nameSpan);

    const metaSpan = document.createElement('span');
    metaSpan.className = 'server-meta';
    metaSpan.textContent = getProtocolHost(link) + ' · ' + probeHint(verificationStatus || t('Не проверен'));
    const score = rating(link, ping);
    const quality = document.createElement('span');
    quality.className = 'quality-score';
    quality.textContent = score.total ? t('Успешно ') + score.score + t('% · проверок: ') + score.total : t('Нет оценок');
    detailsDiv.appendChild(quality);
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
            badge.innerText = language === 'en' ? 'Check failed' : 'Сбой проверки';
            badge.title = probeHint(verificationStatus);
        } else {
            badge.className = 'ping-badge' + (ping > 300 ? ' high' : (ping > 150 ? ' medium' : ''));
            badge.innerText = `HTTPS ${ping} ms`;
            if (verificationStatus === 'Частичная доступность') badge.className = 'ping-badge medium';
        }
        pingArea.appendChild(badge);
    }
    if (appState.speeds[link]) {
        const result = document.createElement('span');
        result.className = 'quality-score';
        result.textContent = appState.speeds[link].toFixed(1) + t(' Мбит/с');
        pingArea.append(result);
    }
    const check = document.createElement('button');
    check.className = 'speed-test';
    check.textContent = appState.testingSpeed === link ? t('Замер…') : t('Проверить ▾');
    check.disabled = loading || !!appState.testingSpeed;
    check.onclick = e => {
        e.stopPropagation();
        if (['CONNECTED','CONNECTING'].includes(appState.vpnState)) return showToast(t('Отключите VPN и повторите проверку.'));
        serverMenu(getDisplayLabel(link), t('Выберите проверку'), [
            [t('Доступность и задержка'), () => sendToHost('checkServerPing', {link})],
            [t('Скорость загрузки · 2 МБ'), () => {
                appState.testingSpeed = link;
                renderLists();
                sendToHost('testSpeed', {link});
            }]
        ]);
    };
    pingArea.appendChild(check);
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
    copyBtn.title = t('Копировать ссылку');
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
        delBtn.title = t('Удалить сервер');
        delBtn.innerHTML = `
            <svg viewBox="0 0 24 24" width="16" height="16">
                <path fill="currentColor" d="M6 19c0 1.1.9 2 2 2h8c1.1 0 2-.9 2-2V7H6v12zM19 4h-3.5l-1-1h-5l-1 1H5v2h14V4z"/>
            </svg>
        `;
        delBtn.addEventListener('click', (e) => {
            e.stopPropagation();
            if (confirm(t("Удалить этот сервер из списка?"))) {
                sendToHost('deleteConfig', { link });
            }
        });
        actionsDiv.appendChild(delBtn);
    }

    const toggle = document.createElement('button');
    toggle.className = 'speed-test';
    const details = document.createElement('div');
    details.className = 'server-details';
    details.append(metaSpan, actionsDiv);
    details.onclick = e => e.stopPropagation();
    const expand = open => {
        details.hidden = !open;
        toggle.textContent = open ? t('Скрыть ▴') : t('Подробнее ▾');
        toggle.setAttribute('aria-expanded', String(open));
    };
    expand(expandedServers.has(link));
    toggle.onclick = e => {
        e.stopPropagation();
        if (details.hidden) expandedServers.add(link); else expandedServers.delete(link);
        expand(details.hidden);
    };
    card.append(toggle, details);
    return card;
}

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
        view.innerHTML = '<div class="log-line empty">' + t('Логи отсутствуют') + '</div>';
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

        let protocol = link.split("://")[0];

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
    toast.innerText = hostText(message);
    container.appendChild(toast);

    // Trigger enter animation
    requestAnimationFrame(() => toast.classList.add('show'));

    setTimeout(() => {
        toast.classList.remove('show');
        toast.classList.add('hide');
        toast.addEventListener('transitionend', () => toast.remove());
    }, durationMs);
}
