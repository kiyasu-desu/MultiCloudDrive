import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  validatePr,
  validatePrBody,
  validatePrTitle,
} from './validate-pr.mjs';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const TEMPLATE_PATH = path.resolve(__dirname, '..', 'pull_request_template.md');

const VALID_BODY = `## 背景与目标

实现 PR 标题与正文模板约束，统一仓库协作规范。

## 核心改动

- 新增 \`.github/pull_request_template.md\`
- 新增校验脚本与单元测试
- 新增 GitHub Actions 工作流

## 验证情况

- \`node --test .github/scripts/validate-pr.test.mjs\` 全部通过
`;

describe('validatePrTitle', () => {
  it('accepts real historical PR titles and mixed Chinese/English technical terms', () => {
    const validTitles = [
      'feat(recycle): 实现虚拟回收站批量软删除、目录级联隔离与操作快照落库',
      'feat(web): 实现多类型在线流式预览弹窗并升级扫描弹窗目录树选择器',
      'feat(web): 实现智能路由拖拽上传队列弹窗并接入 VFS 文件工作台',
      'feat(web): 实现 VFS 统一文件工作台、目录树操作与移动选择器弹窗',
      'feat(vfs): 实现流式下载、RFC 9110 Range 在线预览、XSS 防护与读取异常降级',
      'feat(vfs): 实现智能路由流式上传、短事务入库与失败物理对象补偿删除',
      'fix(infra): 后端接入 .env 端口配置并将 CORS 来源动态配置化',
      'chore(repo): 添加 PR 标题与正文模板及自动校验工作流',
      'feat(docs): 补充资料说明与架构演进记录',
      'feat(throttle): 实现全局动态令牌桶与限流输入流核心组件',
    ];

    for (const title of validTitles) {
      assert.deepEqual(
        validatePrTitle(title),
        [],
        `expected valid title to pass: ${title}`,
      );
    }
  });

  it('rejects empty, multiline, padded, and overlong titles', () => {
    assert.ok(validatePrTitle('').length > 0);
    assert.ok(validatePrTitle('   ').length > 0);
    assert.ok(
      validatePrTitle('feat(web): 实现列表\n第二行').length > 0,
    );
    assert.ok(validatePrTitle(' feat(web): 实现列表').length > 0);
    assert.ok(validatePrTitle('feat(web): 实现列表 ').length > 0);

    const overlong = `feat(web): ${'超'.repeat(95)}`;
    assert.ok(overlong.length > 100);
    assert.ok(
      validatePrTitle(overlong).some((msg) => msg.includes('100')),
    );
  });

  it('rejects invalid Conventional Commits syntax', () => {
    const invalidSyntax = [
      'feat: 缺少模块作用域说明',
      'feat(web)：全角冒号分隔描述',
      'feat(web):缺少冒号后空格',
      'feat(web):  冒号后双空格',
    ];

    for (const title of invalidSyntax) {
      assert.ok(
        validatePrTitle(title).length > 0,
        `expected invalid syntax to fail: ${title}`,
      );
    }
  });

  it('rejects unknown type or scope', () => {
    assert.ok(
      validatePrTitle('feature(web): 新增用户设置页面').some((msg) =>
        msg.includes('type'),
      ),
    );
    assert.ok(
      validatePrTitle('feat(unknown): 新增未知模块能力').some((msg) =>
        msg.includes('scope'),
      ),
    );
  });

  it('rejects too-short subject', () => {
    assert.ok(
      validatePrTitle('feat(web): 修复').some((msg) => msg.includes('过短')),
    );
  });

  it('rejects pure English or insufficient Chinese characters', () => {
    assert.ok(
      validatePrTitle('feat(recycle): add soft delete endpoint').some((msg) =>
        msg.includes('简体中文'),
      ),
    );
    assert.ok(
      validatePrTitle('feat(web): fix 树 bug').some((msg) =>
        msg.includes('至少包含 2 个汉字'),
      ),
    );
  });

  it('rejects traditional Chinese characters and lists them', () => {
    const errors = validatePrTitle('feat(recycle): 實現虛擬回收站軟刪除');
    assert.ok(errors.length > 0);
    const traditionalError = errors.find((msg) => msg.includes('繁体字'));
    assert.ok(traditionalError);
    for (const ch of ['實', '現', '虛', '擬', '軟', '刪']) {
      assert.ok(
        traditionalError.includes(ch),
        `expected error message to include ${ch}: ${traditionalError}`,
      );
    }
  });

  it('rejects Japanese kana and Korean Hangul', () => {
    assert.ok(
      validatePrTitle('feat(web): 実装する预览弹窗组件').some((msg) =>
        msg.includes('日文假名'),
      ),
    );
    assert.ok(
      validatePrTitle('feat(web): 구현预览弹窗组件').some((msg) =>
        msg.includes('韩文谚文'),
      ),
    );
  });
});

describe('validatePrBody', () => {
  it('accepts a valid PR body with all required sections', () => {
    assert.deepEqual(validatePrBody(VALID_BODY), []);
  });

  it('accepts CRLF line endings, extra sections, and fenced examples containing pseudo-headings', () => {
    const crlfBody = [
      '## 背景与目标',
      '',
      '演示 CRLF 换行与代码块内示例标题不会干扰解析。',
      '',
      '## 核心改动',
      '',
      '```markdown',
      '## 背景与目标',
      '<!-- 示例注释 -->',
      '```',
      '',
      '## REST 接口契约',
      '',
      '- `POST /api/v1/demo`',
      '',
      '## 验证情况',
      '',
      '- 已执行单测并通过',
    ].join('\r\n');

    assert.deepEqual(validatePrBody(crlfBody), []);
  });

  it('rejects empty or whitespace-only bodies', () => {
    assert.equal(validatePrBody('').length, 3);
    assert.equal(validatePrBody('   \n\t  ').length, 3);
  });

  it('rejects missing required sections', () => {
    const missingOne = `## 背景与目标\n\n补充说明。\n\n## 核心改动\n\n- 改动 A\n`;
    const errors = validatePrBody(missingOne);
    assert.equal(errors.length, 1);
    assert.ok(errors[0].includes('验证情况'));
  });

  it('rejects unmodified pull_request_template.md', () => {
    const rawTemplate = fs.readFileSync(TEMPLATE_PATH, 'utf8');
    const errors = validatePrBody(rawTemplate);
    assert.equal(errors.length, 3);
    for (const section of ['背景与目标', '核心改动', '验证情况']) {
      assert.ok(
        errors.some((msg) => msg.includes(section)),
        `expected template error for section ${section}: ${errors.join('; ')}`,
      );
    }
  });

  it('rejects sections containing only empty lists, horizontal rules, or empty code fences', () => {
    const body = `## 背景与目标

- 
* 

## 核心改动

---
***

## 验证情况

\`\`\`bash
   
\`\`\`
`;
    const errors = validatePrBody(body);
    assert.equal(errors.length, 3);
    for (const error of errors) {
      assert.ok(error.includes('缺少有效内容'));
    }
  });

  it('rejects duplicate required sections', () => {
    const duplicated = `${VALID_BODY}\n## 核心改动\n\n重复章节内容。\n`;
    const errors = validatePrBody(duplicated);
    assert.equal(errors.length, 1);
    assert.ok(errors[0].includes('重复'));
    assert.ok(errors[0].includes('核心改动'));
  });
});

describe('validatePr', () => {
  it('returns valid=true when both title and body pass', () => {
    const result = validatePr({
      title: 'chore(repo): 添加 PR 标题与正文模板及自动校验工作流',
      body: VALID_BODY,
    });
    assert.equal(result.valid, true);
    assert.deepEqual(result.errors, []);
  });

  it('aggregates title and body errors when both fail', () => {
    const result = validatePr({
      title: 'feat(repo): add pr template',
      body: '',
    });
    assert.equal(result.valid, false);
    assert.ok(result.errors.length >= 4);
  });
});
