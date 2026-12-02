'use strict';

const fs = require('node:fs/promises');
const path = require('node:path');

function locations(text) {
  const lines = text.split(/\r?\n/);
  const locations = [];
  if (!/"version"\s*:\s*1\s*[,}]/.test(text)) return locations;
  for (let index = 0; index < lines.length; index++) {
    const property = /^ {4}"location"\s*:\s*("(?:[^"\\]|\\.)*")/.exec(lines[index]);
    if (!property) continue;
    let source;
    try { source = JSON.parse(property[1]); } catch { continue; }
    const value = /^(.*\.spp):([1-9]\d*)$/.exec(source);
    if (!value || path.isAbsolute(value[1]) || value[1].split(/[\\/]/).includes('..')) continue;
    const sourceLine = Number(value[2]);
    if (!Number.isSafeInteger(sourceLine)) continue;
    const start = property[0].lastIndexOf(property[1]) + 1;
    locations.push({ file: value[1], sourceLine, index, start, end: start + property[1].length - 2 });
  }
  return locations;
}

async function sourceFile(file, directory, workspace, roots) {
  for (let base = directory; ; base = path.dirname(base)) {
    const relative = path.relative(workspace, base);
    if (relative === '..' || relative.startsWith('..' + path.sep) || path.isAbsolute(relative)) return;
    for (const root of roots) {
      const source = path.resolve(base, root, file);
      try {
        if ((await fs.stat(source)).isFile()) return source;
      } catch (error) {
        if (!['ENOENT', 'ENOTDIR', 'EACCES', 'EPERM'].includes(error.code)) throw error;
      }
    }
    if (base === workspace || base === path.dirname(base)) return;
  }
}

function registerTraceLinks(vscode, context) {
  context.subscriptions.push(vscode.languages.registerDocumentLinkProvider({ scheme: 'file', language: 'spp-trace' }, {
    async provideDocumentLinks(document) {
      const workspace = vscode.workspace.getWorkspaceFolder(document.uri);
      if (!workspace) return [];
      const roots = vscode.workspace.getConfiguration('spp', document.uri).get('sourceRoots', ['src/main/spp']);
      const directory = path.dirname(document.uri.fsPath);
      const files = new Map();
      const links = [];
      for (const location of locations(document.getText())) {
        if (!files.has(location.file))
          files.set(location.file, await sourceFile(location.file, directory, workspace.uri.fsPath, roots));
        const source = files.get(location.file);
        if (!source) continue;
        const range = new vscode.Range(location.index, location.start, location.index, location.end);
        links.push(new vscode.DocumentLink(range, vscode.Uri.file(source).with({ fragment: 'L' + location.sourceLine })));
      }
      return links;
    }
  }));
}

module.exports = { locations, registerTraceLinks };
