// Run only inside a network-isolated BuildKit RUN with the verified snapshot mounted read-only.
'use strict';
const fs = require('node:fs');
const http = require('node:http');
const crypto = require('node:crypto');
const {spawn} = require('node:child_process');
const root = __dirname;
const command = Buffer.from(process.argv[2], 'base64').toString('utf8');
const lock = 'pnpm-lock.yaml';
const expected = fs.readFileSync(root + '/lock.sha256', 'utf8').trim();
if (!/^pnpm\s/.test(command) || !fs.lstatSync(lock).isFile() ||
    crypto.createHash('sha256').update(fs.readFileSync(lock)).digest('hex') !== expected) {
    throw Error('BuildKit pnpm lock differs from the approved source.');
}
const packages = JSON.parse(fs.readFileSync(root + '/registry.json', 'utf8'));
const archives = new Map();
const server = http.createServer((req, res) => {
    if (req.method !== 'GET') return res.writeHead(405).end();
    let path;
    try { path = decodeURIComponent(req.url); } catch { return res.writeHead(400).end(); }
    const file = archives.get(path);
    if (file) {
        res.writeHead(200, {'Content-Type': 'application/octet-stream', 'Content-Length': fs.statSync(file).size});
        return fs.createReadStream(file).on('error', () => res.destroy()).pipe(res);
    }
    const name = path.slice(1);
    if (!Object.hasOwn(packages, name)) return res.writeHead(404).end();
    res.writeHead(200, {'Content-Type': 'application/json'}).end(JSON.stringify(packages[name]));
});
server.listen(0, '127.0.0.1', () => {
    const registry = 'http://127.0.0.1:' + server.address().port + '/';
    for (const pkg of Object.values(packages)) {
        for (const release of Object.values(pkg.versions)) {
            const path = release.dist.tarball;
            if (!path.startsWith('/') || path.includes('..')) throw Error('Invalid locked pnpm path.');
            const file = root + '/registry' + path;
            if (fs.existsSync(file)) archives.set(path, file);
            release.dist.tarball = registry + path.slice(1);
        }
    }
    const env = {...process.env, npm_config_registry: registry, pnpm_config_registry: registry,
                 NO_PROXY: 'localhost,127.0.0.1', no_proxy: 'localhost,127.0.0.1'};
    const child = spawn('/bin/sh', ['-ec', 'exec ' + command + ' --registry=' + registry + ' --config.fetch-retries=0'],
                        {stdio: 'inherit', env});
    child.on('exit', code => {
        process.exitCode = code ?? 1;
        server.close();
        server.closeAllConnections?.();
    });
});
