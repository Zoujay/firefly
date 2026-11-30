// Hash routes look like #/inbox?category=JOB&status=FAILURE.

export function parseHash() {
    const raw = window.location.hash.replace(/^#\/?/, '');
    const [path = '', query = ''] = raw.split('?');
    return { path: path.replace(/\/+$/, ''), params: new URLSearchParams(query) };
}

export function hrefFor(path, params = {}) {
    const entries = Object.entries(params).filter(([, value]) => value !== undefined && value !== null && value !== '');
    const query = new URLSearchParams(entries).toString();
    return `#/${path}${query ? `?${query}` : ''}`;
}

export function navigate(path, params) {
    window.location.hash = hrefFor(path, params);
}
