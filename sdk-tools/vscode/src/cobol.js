'use strict';

// COBOL2SPP commands (membership build). They shell out to the local `c2s` engine, which runs the
// inventory, scaffolding, build-host difftest, decision log, report and local metering steps.
// No sign-in, licensing or token handling lives here: the existing account flow in extension.js is the
// only place that talks to the platform. Phase 0 keeps the entitlement check disabled by default.

const { spawn } = require('node:child_process');
const path = require('node:path');
const { StringDecoder } = require('node:string_decoder');

const PROGRAM = /^[A-Za-z][A-Za-z0-9_-]{0,31}$/;

function runEngine(executable, argumentsList, options = {}) {
  if (options.cancellation?.isCancellationRequested) return Promise.reject(new Error('COBOL operation cancelled.'));
  const spawnProcess = options.spawn || spawn;
  return new Promise((resolve, reject) => {
    const child = spawnProcess(executable, argumentsList, { cwd: options.cwd, shell: false, windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'] });
    const decoder = new StringDecoder('utf8');
    let stdout = '';
    let done = false;
    const finish = (error, value) => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      subscription?.dispose?.();
      if (error) reject(error); else resolve(value);
    };
    const timer = setTimeout(() => { finish(new Error('COBOL operation timed out.')); child.kill(); }, options.timeout || 4 * 3600 * 1000);
    const subscription = options.cancellation?.onCancellationRequested?.(() => { finish(new Error('COBOL operation cancelled.')); child.kill(); });
    child.once('error', () => finish(new Error('Cannot start the COBOL engine. Check the spp.cobol.engine setting.')));
    child.stdout.on('data', chunk => {
      stdout += decoder.write(chunk);
      if (Buffer.byteLength(stdout) > 8 * 1024 * 1024) { child.kill(); finish(new Error('COBOL engine response exceeded the size limit.')); }
    });
    child.stderr.on('data', chunk => options.onDiagnostic?.(chunk.toString('utf8')));
    child.once('close', () => {
      if (done) return;
      stdout += decoder.end();
      const line = stdout.trim().split(/\r?\n/).filter(Boolean).pop();
      try {
        const response = JSON.parse(line);
        if (response.ok === false && response.error && !response.program) finish(new Error(`COBOL engine: ${response.error}`));
        else finish(null, response);
      } catch { finish(new Error('Invalid COBOL engine response. Check the engine version.')); }
    });
  });
}

function registerCobolCommands({ vscode, output, register, spawn: spawnProcess }) {
  function settings() {
    const configuration = vscode.workspace.getConfiguration('spp');
    return { engine: configuration.get('cobol.engine', 'c2s'), config: configuration.get('cobol.config', ''),
      requireMembership: configuration.get('cobol.requireMembership', false) };
  }
  async function workspaceFolder() {
    const folders = vscode.workspace.workspaceFolders || [];
    const folder = folders.length === 1 ? folders[0] : await vscode.window.showWorkspaceFolderPick();
    if (!folder || folder.uri.scheme !== 'file') throw new Error('Open a filesystem workspace first.');
    return folder.uri.fsPath;
  }
  async function engine(argumentsList, { cancellation, timeout } = {}) {
    const { engine: executable, config, requireMembership } = settings();
    if (requireMembership) throw new Error('COBOL2SPP membership entitlement is not available on the platform yet.');
    const cwd = await workspaceFolder();
    const full = ['--json', '--workspace', cwd, ...(config ? ['--config', config] : []), ...argumentsList];
    return runEngine(executable, full, { cwd, cancellation, timeout, spawn: spawnProcess, onDiagnostic: text => output.append(text) });
  }
  async function programName(prompt) {
    const value = await vscode.window.showInputBox({ prompt, validateInput: v => PROGRAM.test(v || '') ? null : 'Letters, digits, - and _ (max 32), starting with a letter.' });
    if (value === undefined) return undefined;
    if (!PROGRAM.test(value)) throw new Error('Invalid program name.');
    return value.toUpperCase();
  }
  async function open(file) {
    const document = await vscode.workspace.openTextDocument(vscode.Uri.file(file));
    await vscode.window.showTextDocument(document);
  }
  function progress(title, action) {
    return vscode.window.withProgress({ location: vscode.ProgressLocation.Notification, title, cancellable: true },
      (_progress, cancellation) => action(cancellation));
  }

  register('spp.cobol.inventory', async () => {
    const picked = await vscode.window.showOpenDialog({ canSelectFiles: false, canSelectFolders: true, canSelectMany: false,
      title: 'Select the COBOL source root (read only)' });
    if (!picked?.length || picked[0].scheme !== 'file') return;
    const result = await progress('S++ COBOL Inventory', cancellation => engine(['inventory', picked[0].fsPath, '--quiet'], { cancellation }));
    output.appendLine(JSON.stringify(result));
    vscode.window.showInformationMessage(`COBOL inventory: ${result.totals.programs} programs, ${result.totals.members} copybooks, ${result.totals.effective} effective lines.`);
    await open(path.join(result.output, 'inventory.md'));
    return result;
  });
  register('spp.cobol.convert', async () => {
    const program = await programName('COBOL program to convert (as named in the inventory)');
    if (!program) return;
    const init = await engine(['init', program]);
    const brief = await engine(['brief', program, '--role', 'lead', '--output', path.join(init.directory, 'lead-brief.md')]);
    output.appendLine(JSON.stringify({ init, role: brief.role }));
    vscode.window.showInformationMessage(`${program}: scaffold written (${init.written.length} files). The lead brief is ready; model-driven steps stay manual in phase 0.`);
    await open(path.join(init.directory, 'lead-brief.md'));
    return init;
  });
  register('spp.cobol.accept', async () => {
    const program = await programName('COBOL program to accept (difftest plus all regression suites)');
    if (!program) return;
    const result = await progress(`S++ COBOL Accept ${program}`, cancellation => engine(['accept', program], { cancellation }));
    output.appendLine(JSON.stringify(result));
    if (result.result !== 'pass') {
      vscode.window.showErrorMessage(`${program}: accept FAILED. ${result.error || 'See the S++ output channel.'}`);
      return result;
    }
    const metering = await engine(['meter', program]);
    vscode.window.showInformationMessage(`${program}: accepted. Local metering record written (${metering.effectiveLines} effective lines).`);
    return result;
  });
  register('spp.cobol.report', async () => {
    const program = await programName('COBOL program for the equivalence report');
    if (!program) return;
    const result = await engine(['report', program]);
    await open(result.report);
    return result;
  });
  register('spp.cobol.decisions', async () => {
    const choice = await vscode.window.showQuickPick(['List decisions', 'Add decision'], { title: 'S++ COBOL Decisions' });
    if (!choice) return;
    if (choice === 'List decisions') {
      const result = await engine(['decisions', 'list']);
      for (const d of result.decisions) output.appendLine(`${d.id}  ${d.date}  ${d.program}  ${d.title}  [${d.status}]`);
      output.show(true);
      vscode.window.showInformationMessage(`${result.decisions.length} decisions recorded.`);
      return result;
    }
    const program = await programName('Program the decision belongs to');
    if (!program) return;
    const title = await vscode.window.showInputBox({ prompt: 'Decision title' });
    const question = title && await vscode.window.showInputBox({ prompt: 'Question' });
    const adopted = question && await vscode.window.showInputBox({ prompt: 'Adopted option and reason' });
    if (!adopted) return;
    const result = await engine(['decisions', 'add', '--program', program, '--title', title, '--question', question, '--adopted', adopted]);
    vscode.window.showInformationMessage(`Decision ${result.id} recorded.`);
    return result;
  });
}

module.exports = { registerCobolCommands, runEngine };
