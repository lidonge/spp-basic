'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const { registerCobolCommands, runEngine } = require('../src/cobol');
const manifest = require('../package.json');

function fakeSpawn(responses, calls) {
  return (executable, argumentsList, options) => {
    calls.push({ executable, argumentsList, options });
    const child = new EventEmitter();
    child.stdout = new EventEmitter();
    child.stderr = new EventEmitter();
    child.kill = () => {};
    const response = responses.shift();
    setImmediate(() => {
      if (response !== undefined) child.stdout.emit('data', Buffer.from(typeof response === 'string' ? response : JSON.stringify(response) + '\n'));
      child.emit('close', 0);
    });
    return child;
  };
}

function harness({ responses = [], inputs = [], engine = 'c2s', requireMembership = false } = {}) {
  const calls = [], commands = new Map(), messages = [], errors = [], opened = [];
  const vscode = {
    workspace: {
      workspaceFolders: [{ uri: { scheme: 'file', fsPath: '/work' } }],
      getConfiguration: () => ({ get: (name, fallback) => name === 'cobol.engine' ? engine : name === 'cobol.requireMembership' ? requireMembership : fallback }),
      openTextDocument: async uri => ({ uri }) },
    window: {
      showInputBox: async () => inputs.shift(),
      showQuickPick: async () => inputs.shift(),
      showOpenDialog: async () => [{ scheme: 'file', fsPath: '/cobol-root' }],
      showTextDocument: async document => opened.push(document.uri.fsPath),
      showInformationMessage: value => messages.push(value),
      showErrorMessage: value => errors.push(value),
      withProgress: async (_options, action) => action({ report() {} }, {}) },
    Uri: { file: fsPath => ({ scheme: 'file', fsPath }) },
    ProgressLocation: { Notification: 1 } };
  const output = { append() {}, appendLine() {}, show() {} };
  registerCobolCommands({ vscode, output, register: (name, action) => commands.set(name, action), spawn: fakeSpawn(responses, calls) });
  return { commands, calls, messages, errors, opened };
}

test('manifest declares every registered COBOL command and the settings', () => {
  const host = harness();
  const declared = manifest.contributes.commands.map(c => c.command).filter(c => c.startsWith('spp.cobol.')).sort();
  assert.deepEqual([...host.commands.keys()].sort(), declared);
  for (const key of ['spp.cobol.engine', 'spp.cobol.config', 'spp.cobol.requireMembership']) assert.ok(manifest.contributes.configuration.properties[key], key);
  assert.equal(manifest.contributes.configuration.properties['spp.cobol.engine'].scope, 'machine');
});

test('inventory calls the engine without a shell and opens the summary', async () => {
  const host = harness({ responses: [{ ok: true, totals: { programs: 3, members: 2, effective: 40 }, output: '/work/.c2s' }] });
  await host.commands.get('spp.cobol.inventory')();
  const call = host.calls[0];
  assert.equal(call.executable, 'c2s');
  assert.deepEqual(call.argumentsList, ['--json', '--workspace', '/work', 'inventory', '/cobol-root', '--quiet']);
  assert.equal(call.options.shell, false);
  assert.deepEqual(host.opened, ['/work/.c2s/inventory.md']);
  assert.match(host.messages[0], /3 programs/);
});

test('invalid program names never reach the engine', async () => {
  const host = harness({ inputs: ['--evil'] });
  await assert.rejects(host.commands.get('spp.cobol.accept')(), /Invalid program name/);
  assert.equal(host.calls.length, 0);
});

test('accept writes the metering record only after a pass', async () => {
  const pass = harness({ inputs: ['alpha01'], responses: [{ ok: true, result: 'pass', program: 'ALPHA01' }, { ok: true, effectiveLines: 12 }] });
  await pass.commands.get('spp.cobol.accept')();
  assert.deepEqual(pass.calls.map(c => c.argumentsList[3]), ['accept', 'meter']);
  assert.equal(pass.calls[0].argumentsList[4], 'ALPHA01');
  assert.match(pass.messages[0], /12 effective lines/);
  const fail = harness({ inputs: ['ALPHA01'], responses: [{ ok: false, result: 'fail', program: 'ALPHA01', error: 'difftest gate not met' }] });
  await fail.commands.get('spp.cobol.accept')();
  assert.equal(fail.calls.length, 1);
  assert.match(fail.errors[0], /accept FAILED.*difftest gate/);
});

test('engine errors surface and the entitlement switch blocks every command', async () => {
  const broken = harness({ inputs: ['ALPHA01'], responses: [{ ok: false, error: 'no accept result' }] });
  await assert.rejects(broken.commands.get('spp.cobol.report')(), /no accept result/);
  const gated = harness({ inputs: ['ALPHA01'], requireMembership: true });
  await assert.rejects(gated.commands.get('spp.cobol.report')(), /entitlement is not available/);
  assert.equal(gated.calls.length, 0);
});

test('runEngine rejects garbage output and cancelled operations', async () => {
  await assert.rejects(runEngine('c2s', [], { spawn: fakeSpawn(['not json'], []) }), /Invalid COBOL engine response/);
  await assert.rejects(runEngine('c2s', [], { cancellation: { isCancellationRequested: true } }), /cancelled/);
});
