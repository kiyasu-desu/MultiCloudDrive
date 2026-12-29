import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  checkContentForPathLeaks,
  checkForbiddenFilePaths,
  scanRepository,
} from './check-sanitization.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, '..', '..');

describe('checkForbiddenFilePaths', () => {
  it('blocks local env files, local override configs, and private keys', () => {
    const forbidden = [
      '.env',
      '.env.local',
      '.env.prod.local',
      'back/src/main/resources/application-local.yml',
      'back/src/main/resources/application-local.properties',
      'certs/server.pem',
      'keys/tls.key',
      'deploy/id_rsa',
      'id_ed25519',
    ];

    const violations = checkForbiddenFilePaths(forbidden);
    assert.equal(violations.length, forbidden.length);
    for (const file of forbidden) {
      assert.ok(
        violations.some((item) => item.file === file),
        `expected violation for ${file}`,
      );
    }
  });

  it('allows example templates and regular repository files', () => {
    const allowed = [
      '.env.example',
      '.env.template',
      'back/src/main/resources/application-local.yml.example',
      'back/src/test/resources/application-test.yml',
      'README.md',
    ];

    assert.deepEqual(checkForbiddenFilePaths(allowed), []);
  });
});

describe('checkContentForPathLeaks', () => {
  it('blocks Windows user paths, Unix home paths, file URIs, and personal drive paths', () => {
    const samples = [
      {
        rule: 'windows-user-path',
        text: 'const p = "C:\\Users\\alice\\project\\secret.txt";',
      },
      {
        rule: 'windows-user-path',
        text: 'const p = "C:\\\\Users\\\\alice\\\\.ssh\\\\config";',
      },
      {
        rule: 'windows-user-path',
        text: 'path = D:/Users/bob/notes.md',
      },
      {
        rule: 'unix-home-path',
        text: 'See /Users/alice/workspace/file.md for details',
      },
      {
        rule: 'unix-home-path',
        text: 'export DATA_DIR=/home/developer/data',
      },
      {
        rule: 'local-file-uri',
        text: '[doc](file:///C:/work/notes.md)',
      },
      {
        rule: 'local-file-uri',
        text: '[doc](file:///Users/alice/notes.md)',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'ref = D:\\work\\文档\\notes.md',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'ref = D:/work/测试/readme.md',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'dir = C:\\Temp\\AppData\\Local',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'dir = D:\\backup\\Desktop',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'dir = C:\\work\\.gemini\\config',
      },
      {
        rule: 'windows-personal-drive-path',
        text: 'dir = D:\\keys\\.ssh',
      },
    ];

    for (const sample of samples) {
      const violations = checkContentForPathLeaks('docs/sample.md', sample.text);
      assert.ok(
        violations.some((item) => item.rule === sample.rule),
        `expected rule ${sample.rule} for sample: ${sample.text} (got ${JSON.stringify(violations)})`,
      );
    }
  });

  it('allows legitimate repository examples and test paths', () => {
    const safeLines = [
      '"C:\\Windows\\win.ini"',
      '"C:\\data"',
      '例如：/data/multicloud 或 D:\\storage',
      '<D:multistatus xmlns:D="DAV:">',
      'http://127.0.0.1:8088/api/v1/vfs',
    ];

    for (const line of safeLines) {
      assert.deepEqual(
        checkContentForPathLeaks('back/src/test/ExampleTest.java', line),
        [],
        `expected safe line to pass: ${line}`,
      );
    }
  });
});

describe('scanRepository', () => {
  it('passes cleanly on the current repository worktree', () => {
    const result = scanRepository(REPO_ROOT);
    assert.equal(
      result.valid,
      true,
      `unexpected violations: ${JSON.stringify(result.violations, null, 2)}`,
    );
    assert.ok(
      result.scannedFileCount > 20,
      `expected more than 20 scanned files, got ${result.scannedFileCount}`,
    );
  });

  it('passes path leak checks on check-sanitization.mjs itself', () => {
    const scriptPath = path.join(__dirname, 'check-sanitization.mjs');
    const content = fs.readFileSync(scriptPath, 'utf8');
    assert.deepEqual(
      checkContentForPathLeaks('.github/scripts/check-sanitization.mjs', content),
      [],
    );
  });
});
