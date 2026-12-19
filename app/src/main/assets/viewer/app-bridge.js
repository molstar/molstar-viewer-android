(() => {
    'use strict';

    let viewer = null;

    function emit(type, payload = {}) {
        const detail = { type, payload, contractVersion: 1 };
        const event = JSON.stringify(detail);
        console.info(`[MolApp] ${type}`, payload);
        if (window.MolAndroid && typeof window.MolAndroid.postEvent === 'function') {
            window.MolAndroid.postEvent(event);
        }
        window.dispatchEvent(new CustomEvent('molapp-event', { detail }));
    }

    // Android sometimes supplies a document ID or a label without a suffix.
    // Use the running Viewer's registry to validate MIME hints, never a second format list.
    function nativeFileName(name, type, singleFile) {
        const gzip = name.match(/\.gz$/i)?.[0] || '';
        const stem = gzip ? name.slice(0, -gzip.length) : name;
        const suffix = stem.match(/\.([^.]+)$/)?.[1].toLowerCase();
        if (suffix && suffix !== 'bin' && suffix !== 'txt') return name;

        if (!gzip && (type === 'application/zip' || type === 'application/x-zip-compressed')) {
            return `${name}.zip`;
        }
        const subtype = /^(?:chemical|application|model)\/(?:x-)?([a-z0-9-]+)$/.exec(type)?.[1];
        const extension = {
            'mdl-molfile': 'mol',
            'mdl-sdfile': 'sdf',
            'gaussian-cube': 'cube',
            'kinemage': 'kin',
            'netcdf': 'nc',
        }[subtype] || subtype;
        if (extension && viewer.plugin?.dataFormats?.extensions?.has(extension)) {
            return `${stem}.${extension}${gzip}`;
        }
        if (singleFile && !suffix) {
            throw new Error('Missing file extension. Keep the original name, e.g. model.pdb or model.cif.gz.');
        }
        return name;
    }

    async function materializeNativeFiles(payload) {
        const descriptors = Array.isArray(payload && payload.files) ? payload.files : [];
        if (descriptors.length === 0) throw new Error('No native files were provided');
        if (typeof File !== 'function') throw new Error('This WebView does not support File objects');

        return Promise.all(descriptors.map(async (descriptor, index) => {
            const url = String(descriptor && descriptor.url || '');
            const type = String(descriptor && descriptor.type || '');
            const name = nativeFileName(
                String(descriptor && descriptor.name || `file-${index + 1}`), type, descriptors.length === 1,
            );
            if (!url) throw new Error(`Native file ${index + 1} has no transport URL`);

            const response = await fetch(url, { cache: 'no-store', credentials: 'same-origin' });
            if (!response.ok) {
                throw new Error(`Could not read native file '${name}' (${response.status})`);
            }
            const blob = await response.blob();
            return new File([blob], name, {
                type: type || blob.type || '',
                lastModified: Date.now(),
            });
        }));
    }

    async function loadNativeFiles(payload) {
        if (!viewer || typeof viewer.loadFiles !== 'function') {
            throw new Error('The bundled Mol* Viewer does not expose loadFiles()');
        }
        const files = await materializeNativeFiles(payload);
        await viewer.loadFiles(files);
    }

    async function dispatch(command) {
        if (!viewer) throw new Error('Viewer is not ready');
        const type = command && command.type;
        const payload = (command && command.payload) || {};
        const batchId = payload.batchId ? String(payload.batchId) : undefined;

        emit('command-started', { type, batchId });
        try {
            if (type !== 'open-files') throw new Error(`Unsupported command: ${String(type)}`);
            await loadNativeFiles(payload);
            emit('command-completed', { type, batchId });
        } catch (error) {
            const message = error instanceof Error ? error.message : String(error);
            emit('error', { type, batchId, message });
            throw error;
        }
    }

    window.MolApp = Object.freeze({
        contractVersion: 1,
        capabilities: Object.freeze({
            nativeFiles: true,
            multipleNativeFiles: true,
            systemTheme: true,
        }),
        dispatch,
        subscribe(listener) {
            const handler = event => listener(event.detail);
            window.addEventListener('molapp-event', handler);
            return () => window.removeEventListener('molapp-event', handler);
        },
    });

    async function initialize() {
        if (!window.molstar || !window.molstar.Viewer ||
            typeof window.molstar.Viewer.create !== 'function') {
            throw new Error('The bundled Mol* Viewer API did not load');
        }

        const customization = window.MolCustomization;
        const viewerOptions = customization && customization.viewerOptions
            ? customization.viewerOptions
            : {};

        // Layer 1 is instantiated with upstream defaults plus only the explicit Layer 3 options.
        viewer = await window.molstar.Viewer.create('app', viewerOptions);
        if (typeof viewer.loadFiles !== 'function') {
            throw new Error('The bundled Mol* Viewer is incompatible: loadFiles() is missing');
        }

        window.__molstarViewer = viewer;
        if (window.MolBoot) window.MolBoot.markReady();
        emit('ready', {
            molstarVersion: window.molstar.version || 'unknown',
            theme: window.MolTheme ? window.MolTheme.getTheme() : 'unknown',
            customizationVersion: customization && customization.contractVersion || 0,
        });
    }

    initialize().catch(error => {
        const message = error instanceof Error ? error.message : String(error);
        if (window.MolBoot) {
            window.MolBoot.fail('boot-error', message, {
                detail: error instanceof Error ? (error.stack || error.message) : String(error),
            });
        } else {
            emit('boot-error', { message });
        }
    });
})();
