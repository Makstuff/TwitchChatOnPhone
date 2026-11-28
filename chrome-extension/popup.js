function generateSyncId(length = 16) {
    const chars = 'abcdefghijkmnopqrstuvwxyz023456789';
    const values = new Uint8Array(length);
    crypto.getRandomValues(values);
    return Array.from(values, (v) => chars[v % chars.length]).join('');
}

function toNtfyTopic(syncId) {
    const trimmed = syncId.trim();
    if (trimmed.startsWith('tcop-') || trimmed.startsWith('dankchat-sync-')) {
        return trimmed;
    }
    return 'tcop-' + trimmed;
}

function formatExactTime(unixSeconds) {
    if (typeof unixSeconds !== 'number' || !Number.isFinite(unixSeconds)) {
        return '';
    }
    const date = new Date(unixSeconds * 1000);
    const pad = (n) => String(n).padStart(2, '0');
    const datePart = `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
    const timePart = `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
    return `${datePart} ${timePart}`;
}

const syncIdEl = document.getElementById('syncId');
const copyBtn = document.getElementById('copyBtn');
const regenerateBtn = document.getElementById('regenerateBtn');
const lastSyncChannelEl = document.getElementById('lastSyncChannel');
const lastSyncTimeEl = document.getElementById('lastSyncTime');

let copyTimer = null;
let fetchRequestId = 0;

function setLastSyncStatus(text, exactTime = '', isMuted = true) {
    lastSyncChannelEl.textContent = text;
    lastSyncChannelEl.classList.toggle('muted', isMuted);
    lastSyncTimeEl.textContent = exactTime;
}

async function fetchLastNotification(syncId) {
    const requestId = ++fetchRequestId;
    if (!syncId || !syncId.trim()) {
        setLastSyncStatus('No Sync ID', '', true);
        return;
    }

    setLastSyncStatus('Checking...', '', true);
    const topic = toNtfyTopic(syncId);

    try {
        const response = await fetch(
            'https://ntfy.sh/' + encodeURIComponent(topic) + '/json?poll=1&since=all',
            { cache: 'no-store' }
        );
        if (requestId !== fetchRequestId) return;

        if (!response.ok) {
            setLastSyncStatus(`Unavailable (${response.status})`, '', true);
            return;
        }

        const body = await response.text();
        if (requestId !== fetchRequestId) return;

        let lastMessage = null;
        for (const rawLine of body.split('\n')) {
            const line = rawLine.trim();
            if (!line) continue;
            try {
                const parsed = JSON.parse(line);
                if (parsed && parsed.event === 'message' && typeof parsed.message === 'string' && parsed.message.trim()) {
                    lastMessage = parsed;
                }
            } catch (_) {}
        }

        if (!lastMessage) {
            setLastSyncStatus('No notifications found', '', true);
            return;
        }

        const channel = lastMessage.message.trim();
        const formattedTime = formatExactTime(lastMessage.time);
        setLastSyncStatus(channel, formattedTime ? `Sent ${formattedTime}` : '', false);
    } catch (_) {
        if (requestId !== fetchRequestId) return;
        setLastSyncStatus('Could not reach ntfy.sh', '', true);
    }
}

chrome.storage.local.get(['syncId'], (items) => {
    if (items.syncId) {
        syncIdEl.textContent = items.syncId;
        fetchLastNotification(items.syncId);
    } else {
        const syncId = generateSyncId(16);
        chrome.storage.local.set({ syncId }, () => {
            syncIdEl.textContent = syncId;
            fetchLastNotification(syncId);
        });
    }
});

chrome.storage.onChanged.addListener((changes, area) => {
    if (area !== 'local') return;
    if (changes.syncId && changes.syncId.newValue) {
        syncIdEl.textContent = changes.syncId.newValue;
        fetchLastNotification(changes.syncId.newValue);
    } else if (changes.lastSyncedTime && changes.lastSyncedTime.newValue) {
        const currentSyncId = syncIdEl.textContent.trim();
        if (currentSyncId && currentSyncId !== '...') {
            fetchLastNotification(currentSyncId);
        }
    }
});

copyBtn.addEventListener('click', () => {
    const value = syncIdEl.textContent.trim();
    if (!value || value === '...') return;
    navigator.clipboard.writeText(value).then(() => {
        copyBtn.classList.add('copied');
        if (copyTimer) clearTimeout(copyTimer);
        copyTimer = setTimeout(() => {
            copyBtn.classList.remove('copied');
        }, 1200);
    }).catch(() => {});
});

regenerateBtn.addEventListener('click', () => {
    const syncId = generateSyncId(16);
    chrome.storage.local.set({
        syncId,
        lastSyncedChannel: '',
        lastSyncedTime: 0
    }, () => {
        syncIdEl.textContent = syncId;
        fetchLastNotification(syncId);
    });
});
