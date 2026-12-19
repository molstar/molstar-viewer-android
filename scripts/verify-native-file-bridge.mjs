#!/usr/bin/env node
import fs from 'node:fs';
import vm from 'node:vm';
import assert from 'node:assert/strict';

const events = [];
const loadedBatches = [];

const roots = {
    app: {},
};

const context = {
    console: { ...console, info() {} },
    Blob,
    File,
    Date,
    Promise,
    JSON,
    String,
    Boolean,
    Array,
    Object,
    Error,
    CustomEvent: class {
        constructor(type, options) {
            this.type = type;
            this.detail = options.detail;
        }
    },
    document: {
        getElementById(id) {
            return roots[id] || null;
        },
    },
    fetch: async url => ({
        ok: true,
        status: 200,
        blob: async () => new Blob(
            [`transport:${url}`],
            { type: 'application/octet-stream' },
        ),
    }),
};

context.window = context;
context.dispatchEvent = event => events.push(event.detail);
context.MolAndroid = {
    postEvent(json) {
        events.push(JSON.parse(json));
    },
};
context.MolBoot = {
    markReady() {},
    fail(type, message) {
        throw new Error(`${type}: ${message}`);
    },
};
let listener;
let parserError = false;
context.molstar = {
    version: 'bridge-contract-test',
    Viewer: {
        create: async () => ({
            plugin: {
                dataFormats: { extensions: new Set(['pdb', 'mmcif', 'sdf', 'bcif', 'future', 'map', 'xtc']) },
                events: { log: { subscribe(fn) {
                    listener = fn;
                    return { unsubscribe() { listener = null; } };
                } } },
            },
            loadFiles: async files => {
                if (parserError) listener({ type: 'error', message: 'parse failed' });
                loadedBatches.push(files);
            },
        }),
    },
};

vm.createContext(context);
vm.runInContext(
    fs.readFileSync('app/src/main/assets/viewer/customization.js', 'utf8'),
    context,
);
vm.runInContext(
    fs.readFileSync('app/src/main/assets/viewer/app-bridge.js', 'utf8'),
    context,
);
await new Promise(resolve => setTimeout(resolve, 0));

await context.MolApp.dispatch({
    type: 'open-files',
    payload: {
        batchId: 'contract-batch',
        files: [
            {
                url: 'https://appassets.androidplatform.net/native-files/contract-batch/0',
                name: 'density.map.gz',
                type: 'application/gzip',
            },
            {
                url: 'https://appassets.androidplatform.net/native-files/contract-batch/1',
                name: 'trajectory.xtc',
                type: 'application/octet-stream',
            },
        ],
    },
});

if (loadedBatches.length !== 1 || loadedBatches[0].length !== 2) {
    throw new Error('native file batch was not delegated intact to viewer.loadFiles()');
}
if (loadedBatches[0][0].name !== 'density.map.gz' || loadedBatches[0][1].name !== 'trajectory.xtc') {
    throw new Error('native file names were not preserved for Mol* format recognition');
}
if (!events.some(event => event.type === 'command-completed' && event.payload.batchId === 'contract-batch')) {
    throw new Error('native file completion event did not preserve the transport batch id');
}
assert.equal(loadedBatches[0][0].type, 'application/gzip');
assert.equal(loadedBatches[0][1].type, 'application/octet-stream');

async function openFile(name, type) {
    const url = 'https://appassets.androidplatform.net/native-files/single/0';
    await context.MolApp.dispatch({
        type: 'open-files',
        payload: { batchId: 'single', files: [{ url, name, type }] },
    });
    const [file] = loadedBatches.at(-1);
    assert.equal(file.type, type);
    assert.equal(await file.text(), `transport:${url}`);
    return file.name;
}

assert.equal(await openFile('42', 'chemical/x-pdb'), '42.pdb');
assert.equal(await openFile('download.bin', 'application/x-bcif'), 'download.bin.bcif');
await assert.rejects(openFile('readme.txt', 'text/plain'), /Unsupported file type/);
parserError = true;
await assert.rejects(openFile('broken.pdb', 'chemical/x-pdb'), /could not open/);
assert.equal(listener, null);
parserError = false;
assert.equal(await openFile('model', 'chemical/x-mmcif'), 'model.mmcif');
assert.equal(await openFile('ligands', 'chemical/x-mdl-sdfile'), 'ligands.sdf');
assert.equal(await openFile('model.gz', 'application/x-bcif'), 'model.bcif.gz');
assert.equal(await openFile('model.PDB.GZ', 'chemical/x-mmcif'), 'model.PDB.GZ');
assert.equal(await openFile('session.molx', 'application/zip'), 'session.molx');
assert.equal(await openFile('archive', 'application/zip'), 'archive.zip');
assert.equal(await openFile('label', 'chemical/x-future'), 'label.future');

const batchCount = loadedBatches.length;
for (const names of [['model.pdb', 'saved.molj'], ['a.molx', 'b.molx']]) {
    const files = names.map(name => ({ name, url: 'https://appassets.androidplatform.net/native-files/test/0' }));
    await assert.rejects(context.MolApp.dispatch({ type: 'open-files', payload: { files } }), /separately/);
}
await assert.rejects(openFile('download', 'chemical/x-unknown'), /Missing file extension/);
await assert.rejects(openFile('model.gz', 'application/gzip'), /Missing file extension/);
assert.equal(loadedBatches.length, batchCount);
assert.equal(events.at(-1).type, 'error');
assert.equal(events.at(-1).payload.batchId, 'single');

console.log('Native file bridge contract passed.');
