import path from 'node:path';
import { pathToFileURL } from 'node:url';

/**
 * 允许的 PR / Commit 类型列表（遵循 Conventional Commits）。
 */
export const ALLOWED_TYPES = [
  'feat',
  'fix',
  'refactor',
  'docs',
  'test',
  'chore',
  'style',
  'perf',
  'build',
  'ci',
  'revert',
];

/**
 * 允许的模块 scope 列表。
 * 新增模块 scope 时需同步在此列表补充。
 */
export const ALLOWED_SCOPES = [
  'repo',
  'infra',
  'db',
  'security',
  'storage',
  'source',
  'vfs',
  'recycle',
  'snapshot',
  'dedup',
  'dashboard',
  'throttle',
  'web',
  'docs',
];

/**
 * PR 正文必须包含且不可为空的二级章节标题。
 */
export const REQUIRED_SECTIONS = [
  '背景与目标',
  '核心改动',
  '验证情况',
];

const MAX_TITLE_LENGTH = 100;
const MIN_SUBJECT_LENGTH = 4;
const MIN_HAN_CHARS = 2;

const TITLE_PATTERN = /^([a-z]+)\(([a-z0-9-]+)\): (.+)$/;
const HIRAGANA_OR_KATAKANA_PATTERN = /\p{Script=Hiragana}|\p{Script=Katakana}/u;
const HANGUL_PATTERN = /\p{Script=Hangul}/u;
const HAN_CHAR_PATTERN = /\p{Script=Han}/gu;
const MEANINGFUL_CHAR_PATTERN = /[\p{L}\p{N}]/u;
const FENCE_OPEN_PATTERN = /^\s{0,3}(`{3,}|~{3,})/;
const H2_HEADING_PATTERN = /^##\s+(.+?)\s*$/;
const LIST_PREFIX_PATTERN = /^\s*(?:[-*+]|\d+[.)])\s*/;
const HORIZONTAL_RULE_PATTERN = /^\s*(?:[-*_]\s*){3,}$/;

/**
 * 常见繁体独有字集合（剔除了「料」「覆」「著」等现代简体规范字）。
 */
const TRADITIONAL_CHAR_SET = new Set(
  '與為這個們將從對關於進過還時間後來當該無僅讓給並經應會見點種類項條區號雙單兩萬億總結開啟動發現實體優壓縮擴張長強廣變換轉傳載輸導選擇連續斷鎖錄記寫讀說語請試驗證測檢審認設計劃規範標準題簽檔夾網絡線鏈頁覽預圖畫視頻訊資庫儲備復複歸刪補齊處錯誤異態報攔權機構層級聯離節樹徑數據參響碼編譯執運調適彈顯隱護衛維統務併競緩雲盤組協議憑註釋腳環專業學畢論獨遞歷舊嚴滿終觸銷毀賦獲廢棄遷繞濾綁監聽驅減雜衝滾賬戶鍵欄篩則圍邊蓋虛擬軟餘',
);

/**
 * 校验 PR 标题格式与简体中文要求。
 *
 * @param {string} rawTitle PR 标题
 * @returns {string[]} 校验错误列表；为空表示通过
 */
export function validatePrTitle(rawTitle) {
  const title = typeof rawTitle === 'string' ? rawTitle : '';
  const errors = [];

  if (title.trim().length === 0) {
    return ['PR 标题不能为空，格式须为 type(scope): 简体中文简洁描述。'];
  }

  if (title !== title.trim() || /[\r\n]/.test(title)) {
    errors.push('PR 标题不能包含换行符或首尾空白字符。');
  }

  const normalized = title.trim();
  if (normalized.length > MAX_TITLE_LENGTH) {
    errors.push(
      `PR 标题长度不能超过 ${MAX_TITLE_LENGTH} 个字符（当前 ${normalized.length}）。`,
    );
  }

  const match = TITLE_PATTERN.exec(normalized);
  if (!match) {
    errors.push(
      'PR 标题须符合 "type(scope): 简体中文简洁描述" 格式（英文半角冒号后跟单个空格）。',
    );
    return errors;
  }

  const [, type, scope, subject] = match;

  if (!ALLOWED_TYPES.includes(type)) {
    errors.push(
      `PR 标题 type「${type}」不在允许列表中：${ALLOWED_TYPES.join(', ')}。`,
    );
  }

  if (!ALLOWED_SCOPES.includes(scope)) {
    errors.push(
      `PR 标题 scope「${scope}」不在允许列表中：${ALLOWED_SCOPES.join(', ')}。`,
    );
  }

  if (/^\s/.test(subject)) {
    errors.push('PR 标题冒号后只能跟一个空格，描述不能以空白开头。');
  }

  const trimmedSubject = subject.trim();
  if (trimmedSubject.length < MIN_SUBJECT_LENGTH) {
    errors.push(
      `PR 标题描述过短，至少需要 ${MIN_SUBJECT_LENGTH} 个字符（当前 ${trimmedSubject.length}）。`,
    );
  }

  if (HIRAGANA_OR_KATAKANA_PATTERN.test(trimmedSubject)) {
    errors.push('PR 标题描述须使用简体中文，不能包含日文假名。');
  }

  if (HANGUL_PATTERN.test(trimmedSubject)) {
    errors.push('PR 标题描述须使用简体中文，不能包含韩文谚文。');
  }

  const traditionalHits = [];
  for (const ch of trimmedSubject) {
    if (TRADITIONAL_CHAR_SET.has(ch) && !traditionalHits.includes(ch)) {
      traditionalHits.push(ch);
    }
  }
  if (traditionalHits.length > 0) {
    errors.push(
      `PR 标题描述须使用简体中文，检测到繁体字：${traditionalHits.join('、')}。`,
    );
  }

  const hanMatches = trimmedSubject.match(HAN_CHAR_PATTERN) ?? [];
  if (hanMatches.length < MIN_HAN_CHARS) {
    errors.push(
      `PR 标题描述须使用简体中文（至少包含 ${MIN_HAN_CHARS} 个汉字，允许穿插英文技术术语）。`,
    );
  }

  return errors;
}

/**
 * 识别 Markdown 围栏代码块的闭合行。
 *
 * @param {string} line 当前行
 * @param {string} fenceChar 围栏字符（` 或 ~）
 * @param {number} fenceLength 开围栏长度
 * @returns {boolean} 是否为有效闭合行
 */
function isFenceCloseLine(line, fenceChar, fenceLength) {
  const escaped = fenceChar === '`' ? '`' : '~';
  const closePattern = new RegExp(`^\\s{0,3}${escaped}{${fenceLength},}\\s*$`);
  return closePattern.test(line);
}

/**
 * 按二级标题（## ）拆分 PR 正文，忽略围栏代码块内部的伪标题。
 *
 * @param {string} body PR 正文（已归一化 LF）
 * @returns {Map<string, string[]>} 章节标题到内容块数组（重复标题会保留多项）
 */
export function parseH2Sections(body) {
  const sections = new Map();
  const lines = body.replace(/\r\n?/g, '\n').split('\n');

  let currentHeading = null;
  let currentLines = [];
  let inFence = false;
  let fenceChar = '';
  let fenceLength = 0;

  const flush = () => {
    if (currentHeading === null) {
      return;
    }
    const existing = sections.get(currentHeading) ?? [];
    existing.push(currentLines.join('\n'));
    sections.set(currentHeading, existing);
    currentLines = [];
  };

  for (const line of lines) {
    if (inFence) {
      if (isFenceCloseLine(line, fenceChar, fenceLength)) {
        inFence = false;
        fenceChar = '';
        fenceLength = 0;
      }
      if (currentHeading !== null) {
        currentLines.push(line);
      }
      continue;
    }

    const fenceMatch = FENCE_OPEN_PATTERN.exec(line);
    if (fenceMatch) {
      inFence = true;
      fenceChar = fenceMatch[1][0];
      fenceLength = fenceMatch[1].length;
      if (currentHeading !== null) {
        currentLines.push(line);
      }
      continue;
    }

    const headingMatch = H2_HEADING_PATTERN.exec(line);
    if (headingMatch) {
      flush();
      currentHeading = headingMatch[1].replace(/\s+#+\s*$/, '').trim();
      continue;
    }

    if (currentHeading !== null) {
      currentLines.push(line);
    }
  }

  flush();
  return sections;
}

/**
 * 提取章节中的有效文本内容，去除围栏标记、外部 HTML 注释、空列表项与分隔线。
 *
 * @param {string} sectionContent 章节原始内容
 * @returns {string} 合并后的有效文本
 */
export function extractMeaningfulText(sectionContent) {
  const lines = sectionContent.replace(/\r\n?/g, '\n').split('\n');
  const segments = [];
  let outsideLines = [];
  let inFence = false;
  let fenceChar = '';
  let fenceLength = 0;

  const flushOutside = () => {
    if (outsideLines.length === 0) {
      return;
    }
    const withoutComments = outsideLines
      .join('\n')
      .replace(/<!--[\s\S]*?-->/g, '');
    for (const line of withoutComments.split('\n')) {
      if (HORIZONTAL_RULE_PATTERN.test(line)) {
        continue;
      }
      const cleaned = line.replace(LIST_PREFIX_PATTERN, '').trim();
      if (cleaned.length > 0) {
        segments.push(cleaned);
      }
    }
    outsideLines = [];
  };

  for (const line of lines) {
    if (inFence) {
      if (isFenceCloseLine(line, fenceChar, fenceLength)) {
        inFence = false;
        fenceChar = '';
        fenceLength = 0;
        continue;
      }
      const trimmed = line.trim();
      if (trimmed.length > 0) {
        segments.push(trimmed);
      }
      continue;
    }

    const fenceMatch = FENCE_OPEN_PATTERN.exec(line);
    if (fenceMatch) {
      flushOutside();
      inFence = true;
      fenceChar = fenceMatch[1][0];
      fenceLength = fenceMatch[1].length;
      continue;
    }

    outsideLines.push(line);
  }

  flushOutside();
  return segments.join('\n');
}

/**
 * 校验 PR 正文是否包含全部必填章节且内容非空。
 *
 * @param {string} rawBody PR 正文
 * @returns {string[]} 校验错误列表；为空表示通过
 */
export function validatePrBody(rawBody) {
  const body = typeof rawBody === 'string' ? rawBody : '';
  if (body.trim().length === 0) {
    return REQUIRED_SECTIONS.map(
      (name) => `PR 正文缺少必填章节「## ${name}」`,
    );
  }

  const sections = parseH2Sections(body);
  const errors = [];

  for (const name of REQUIRED_SECTIONS) {
    const entries = sections.get(name);
    if (!entries || entries.length === 0) {
      errors.push(`PR 正文缺少必填章节「## ${name}」`);
      continue;
    }

    if (entries.length > 1) {
      errors.push(`PR 正文包含重复的必填章节「## ${name}」`);
      continue;
    }

    const meaningful = extractMeaningfulText(entries[0]);
    if (!MEANINGFUL_CHAR_PATTERN.test(meaningful)) {
      errors.push(
        `PR 正文「## ${name}」缺少有效内容（不能仅保留模板占位注释或空列表）`,
      );
    }
  }

  return errors;
}

/**
 * 综合校验 PR 标题与正文。
 *
 * @param {{ title?: string, body?: string }} input 待校验对象
 * @returns {{ valid: boolean, errors: string[] }} 校验结果
 */
export function validatePr({ title = '', body = '' } = {}) {
  const errors = [
    ...validatePrTitle(title),
    ...validatePrBody(body),
  ];
  return {
    valid: errors.length === 0,
    errors,
  };
}

/**
 * 转义 GitHub Actions workflow command 消息中的特殊字符。
 *
 * @param {string} message 原始消息
 * @returns {string} 转义后的消息
 */
function escapeAnnotation(message) {
  return message
    .replace(/%/g, '%25')
    .replace(/\r/g, '%0D')
    .replace(/\n/g, '%0A');
}

const isDirectRun = Boolean(
  process.argv[1]
    && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href,
);

if (isDirectRun) {
  const result = validatePr({
    title: process.env.PR_TITLE ?? '',
    body: process.env.PR_BODY ?? '',
  });

  if (result.valid) {
    console.log('✅ PR 标题与正文模板校验通过。');
  } else {
    console.error('❌ PR 标题或正文不符合模板约束：');
    for (const error of result.errors) {
      console.error(`- ${error}`);
      if (process.env.GITHUB_ACTIONS === 'true') {
        console.error(`::error::${escapeAnnotation(error)}`);
      }
    }
    process.exitCode = 1;
  }
}
