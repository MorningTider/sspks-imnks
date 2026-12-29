const fs = require('node:fs')
const { stripTypeScriptTypes } = require('node:module')

fs.mkdirSync('dist')
fs.writeFileSync('dist/smoke.js', stripTypeScriptTypes(fs.readFileSync('main.ts', 'utf8')))
