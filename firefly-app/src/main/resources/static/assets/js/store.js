// Remembers recent pipelines, builds and subscriptions in this browser.
// The backend has no list endpoints for these, so the console keeps its own short history.
// Secrets (webhook secrets, AK/SK) are never written here.

const KEYS = {
    pipelines: 'firefly.console.pipelines',
    builds: 'firefly.console.builds',
    subscriptions: 'firefly.console.subscriptions',
};
const LIMIT = 30;

function read(key) {
    try {
        const value = JSON.parse(window.localStorage.getItem(key) || '[]');
        return Array.isArray(value) ? value : [];
    } catch {
        return [];
    }
}

function write(key, items) {
    try {
        window.localStorage.setItem(key, JSON.stringify(items.slice(0, LIMIT)));
    } catch {
        // Storage can be unavailable (private mode, quota); the console still works without history.
    }
}

function upsert(key, idField, item) {
    const items = read(key);
    const index = items.findIndex((existing) => String(existing[idField]) === String(item[idField]));
    const merged = { ...(index >= 0 ? items[index] : {}), ...item, savedAt: new Date().toISOString() };
    if (index >= 0) {
        items.splice(index, 1);
    }
    items.unshift(merged);
    write(key, items);
    return merged;
}

function remove(key, idField, id) {
    write(
        key,
        read(key).filter((item) => String(item[idField]) !== String(id)),
    );
}

export const store = {
    pipelines: () => read(KEYS.pipelines),
    rememberPipeline: (pipeline) =>
        upsert(KEYS.pipelines, 'uuid', {
            uuid: pipeline.uuid,
            id: pipeline.id ?? null,
            name: pipeline.name,
            triggerOrigin: pipeline.triggerOrigin,
            triggerMode: pipeline.triggerMode,
            triggerMatch: pipeline.triggerMatch,
        }),
    forgetPipeline: (uuid) => remove(KEYS.pipelines, 'uuid', uuid),

    builds: () => read(KEYS.builds),
    rememberBuild: (build) => upsert(KEYS.builds, 'buildId', build),
    forgetBuild: (buildId) => remove(KEYS.builds, 'buildId', buildId),

    subscriptions: () => read(KEYS.subscriptions),
    rememberSubscription: (subscription) => {
        const { secret, ...safe } = subscription;
        return upsert(KEYS.subscriptions, 'subscriptionId', safe);
    },
    updateSubscription: (subscriptionId, changes) => {
        const existing = read(KEYS.subscriptions).find((item) => item.subscriptionId === subscriptionId);
        if (existing) {
            upsert(KEYS.subscriptions, 'subscriptionId', { ...existing, ...changes });
        }
    },
    forgetSubscription: (subscriptionId) => remove(KEYS.subscriptions, 'subscriptionId', subscriptionId),
    subscriptionFor: (fullName) =>
        read(KEYS.subscriptions).find((item) => item.fullName?.toLowerCase() === String(fullName).toLowerCase()),

    clearAll: () => {
        for (const key of Object.values(KEYS)) {
            try {
                window.localStorage.removeItem(key);
            } catch {
                // Ignore unavailable storage.
            }
        }
    },
};
