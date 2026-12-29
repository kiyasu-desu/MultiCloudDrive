import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

/**
 * 跳过内容级本机路径扫描的受控文件路径（如锁文件与包含构造测试用例的自身单测）。
 */
export const CONTENT_SCAN_IGNORE_PATHS = new Set([
  'front/pnpm-lock.yaml',
  '.github/scripts/check-sanitization.test.mjs',
]);

/**
 * 常见的二进制文件扩展名集合。
 */
export const BINARY_EXTENSIONS = new Set([
  '.png',
  '.jpg',
  '.jpeg',
  '.gif',
  '.webp',
  '.ico',
  '.bmp',
  '.svgz',
  '.mp3',
  '.mp4',
  '.wav',
  '.ogg',
  '.webm',
  '.mov',
  '.avi',
  '.pdf',
  '.zip',
  '.tar',
  '.gz',
  '.7z',
  '.rar',
  '.jar',
  '.war',
  '.class',
  '.woff',
  '.woff2',
  '.ttf',
  '.otf',
  '.eot',
  '.exe',
  '.dll',
  '.so',
  '.dylib',
  '.bin',
  '.db',
  '.sqlite',
  '.docx',
  '.xlsx',
  '.pptx',
]);

const ALLOWED_ENV_TEMPLATE_NAMES = new Set([
  '.env.example',
  '.env.template',
  '.env.sample',
]);

const FORBIDDEN_KEY_EXTENSIONS = new Set([
  '.pem',
  '.key',
  '.p12',
  '.pfx',
  '.jks',
  '.keystore',
]);

const FORBIDDEN_KEY_FILENAMES = new Set([
  'id_rsa',
  'id_ed25519',
  'id_ecdsa',
  'id_dsa',
]);

const LOCAL_CONFIG_PATTERN = /^application-local\.(?:yml|yaml|properties)$/i;

/**
 * 通用结构化本机绝对路径与隐私路径检测规则（不硬编码个人用户名或目录名）。
 */
const PATH_LEAK_RULES = [
  {
    id: 'windows-user-path',
    pattern: /\b[A-Za-z]:(?:\\{1,2}|\/)Users(?:\\{1,2}|\/)[^\s"'`<>\\/]+/gi,
    message: '检测到 Windows 用户目录绝对路径，请改为相对路径或占位符。',
  },
  {
    id: 'unix-home-path',
    pattern: /(?:^|[\s"'`(,=:])(?:\/Users\/|\/home\/)[A-Za-z0-9._-]+/g,
    message: '检测到 macOS/Linux 用户主目录绝对路径，请改为相对路径或占位符。',
  },
  {
    id: 'local-file-uri',
    pattern: /file:\/\/\/(?:[A-Za-z]:\/|Users\/|home\/)[^\s"'`<>)]*/gi,
    message: '检测到本地 file:/// 协议绝对路径，请移除或改为仓库相对链接。',
  },
  {
    id: 'windows-personal-drive-path',
    pattern:
      /\b[A-Za-z]:(?:\\{1,2}|\/)(?:[^\s"'`<>)\r\n]*\p{Script=Han}[^\s"'`<>)\r\n]*|(?:[^\s"'`<>)\r\n]*(?:\\{1,2}|\/))?(?:AppData|Desktop|Documents|Downloads|\.gemini|\.ssh|\.aws|\.kube)(?=$|[\\/\s"'`<>)]))/giu,
    message: '检测到疑似个人本机盘符路径（含中文目录或敏感用户目录），请脱敏处理。',
  },
];

/**
 * 统一将路径分隔符规范化为 POSIX `/` 并去除前导 `./`。
 *
 * @param {string} filePath 原始文件路径
 * @returns {string} 规范化路径
 */
function normalizePath(filePath) {
  return filePath.replace(/\\/g, '/').replace(/^\.\//, '');
}

/**
 * 检查受控文件列表中是否包含禁止入库的敏感配置文件或私钥文件。
 *
 * @param {string[]} filePaths 受控文件路径列表
 * @returns {Array<{ file: string, line: null, rule: string, message: string }>} 违规列表
 */
export function checkForbiddenFilePaths(filePaths) {
  const violations = [];

  for (const rawPath of filePaths) {
    const normalized = normalizePath(rawPath);
    const baseName = path.posix.basename(normalized);
    const lowerBase = baseName.toLowerCase();
    const ext = path.posix.extname(lowerBase);

    if (
      (lowerBase === '.env' || lowerBase.startsWith('.env.'))
      && !ALLOWED_ENV_TEMPLATE_NAMES.has(lowerBase)
    ) {
      violations.push({
        file: normalized,
        line: null,
        rule: 'forbidden-env-file',
        message: '禁止将本地 .env 文件提交进 Git（仅允许 .env.example 等脱敏模板）。',
      });
      continue;
    }

    if (LOCAL_CONFIG_PATTERN.test(baseName)) {
      violations.push({
        file: normalized,
        line: null,
        rule: 'forbidden-local-config',
        message: '禁止将本地敏感覆盖配置 application-local.* 提交进 Git（仅允许 *.example 模板）。',
      });
      continue;
    }

    if (
      FORBIDDEN_KEY_EXTENSIONS.has(ext)
      || FORBIDDEN_KEY_FILENAMES.has(lowerBase)
    ) {
      violations.push({
        file: normalized,
        line: null,
        rule: 'forbidden-key-file',
        message: '禁止将私钥或证书库文件提交进 Git。',
      });
    }
  }

  return violations;
}

/**
 * 按行扫描文本内容中的本机绝对路径与隐私路径泄露。
 *
 * @param {string} filePath 相对仓库根目录的文件路径
 * @param {string} content 文件文本内容
 * @returns {Array<{ file: string, line: number, rule: string, match: string, message: string }>} 违规列表
 */
export function checkContentForPathLeaks(filePath, content) {
  const normalized = normalizePath(filePath);
  if (CONTENT_SCAN_IGNORE_PATHS.has(normalized)) {
    return [];
  }

  const violations = [];
  const lines = content.replace(/\r\n?/g, '\n').split('\n');

  for (let index = 0; index < lines.length; index += 1) {
    const lineText = lines[index];
    for (const rule of PATH_LEAK_RULES) {
      rule.pattern.lastIndex = 0;
      const seenMatches = new Set();
      let match;
      while ((match = rule.pattern.exec(lineText)) !== null) {
        const matchedText = match[0].replace(/^[\s"'`(,=:]*/, '');
        if (seenMatches.has(matchedText)) {
          continue;
        }
        seenMatches.add(matchedText);
        violations.push({
          file: normalized,
          line: index + 1,
          rule: rule.id,
          match: matchedText,
          message: rule.message,
        });
      }
    }
  }

  return violations;
}

/**
 * 判断文件扩展名或二进制内容是否应跳过文本扫描。
 *
 * @param {string} filePath 文件路径
 * @param {Buffer} buffer 文件字节内容
 * @returns {boolean} 是否为二进制文件
 */
function isBinaryFile(filePath, buffer) {
  const ext = path.extname(filePath).toLowerCase();
  if (BINARY_EXTENSIONS.has(ext)) {
    return true;
  }
  return buffer.includes(0);
}

/**
 * 扫描 Git 仓库全部受控文件，执行敏感文件与本机路径泄露检测。
 *
 * @param {string} repoRoot 仓库根目录绝对路径
 * @returns {{ valid: boolean, violations: Array<object>, scannedFileCount: number }} 扫描结果
 */
export function scanRepository(repoRoot) {
  const output = execFileSync('git', ['ls-files', '-z'], {
    cwd: repoRoot,
    encoding: 'utf8',
    maxBuffer: 16 * 1024 * 1024,
  });

  const trackedFiles = output
    .split('\0')
    .filter((entry) => entry.length > 0);

  const violations = [...checkForbiddenFilePaths(trackedFiles)];
  let scannedFileCount = 0;

  for (const relativePath of trackedFiles) {
    const normalized = normalizePath(relativePath);
    if (CONTENT_SCAN_IGNORE_PATHS.has(normalized)) {
      continue;
    }

    const fullPath = path.join(repoRoot, relativePath);
    if (!fs.existsSync(fullPath)) {
      continue;
    }

    const stat = fs.statSync(fullPath);
    if (!stat.isFile()) {
      continue;
    }

    const ext = path.extname(relativePath).toLowerCase();
    if (BINARY_EXTENSIONS.has(ext)) {
      continue;
    }

    const buffer = fs.readFileSync(fullPath);
    if (isBinaryFile(relativePath, buffer)) {
      continue;
    }

    scannedFileCount += 1;
    const text = buffer.toString('utf8');
    violations.push(...checkContentForPathLeaks(normalized, text));
  }

  return {
    valid: violations.length === 0,
    violations,
    scannedFileCount,
  };
}

/**
 * 转义 GitHub Actions workflow command 消息中的特殊字符。
 *
 * @param {string} value 原始值
 * @returns {string} 转义后的值
 */
function escapeAnnotation(value) {
  return String(value)
    .replace(/%/g, '%25')
    .replace(/\r/g, '%0D')
    .replace(/\n/g, '%0A');
}

const isDirectRun = Boolean(
  process.argv[1]
    && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href,
);

if (isDirectRun) {
  const repoRoot = path.resolve(process.argv[2] ?? process.cwd());
  const result = scanRepository(repoRoot);

  if (result.valid) {
    console.log(
      `✅ 安全脱敏守卫通过（已扫描 ${result.scannedFileCount} 个受控文本文件，未发现违规）。`,
    );
  } else {
    console.error(`❌ 安全脱敏守卫检测到 ${result.violations.length} 处违规：`);
    for (const violation of result.violations) {
      const location = violation.line !== null
        ? `${violation.file}:${violation.line}`
        : violation.file;
      const detail = violation.match
        ? `${violation.message}（命中：${violation.match}）`
        : violation.message;
      console.error(`- [${violation.rule}] ${location}: ${detail}`);

      if (process.env.GITHUB_ACTIONS === 'true') {
        const lineProp = violation.line !== null ? `,line=${violation.line}` : '';
        console.error(
          `::error file=${escapeAnnotation(violation.file)}${lineProp}::${escapeAnnotation(detail)}`,
        );
      }
    }
    process.exitCode = 1;
  }
}
