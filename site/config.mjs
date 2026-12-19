import { defineConfig } from 'vitepress';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const origin = 'https://sqlapp.github.io';
const base = '/sqlapp/';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

function docItem(lang, docPath, fallbackText) {
  const prefix = lang === 'ja' ? '/ja' : '';
  const filePath = path.join(root, ...(lang === 'ja' ? ['ja'] : []), `${docPath}.md`);
  let text = fallbackText;
  if (!text && fs.existsSync(filePath)) {
    const source = fs.readFileSync(filePath, 'utf8');
    text = source.match(/^# (.+)$/m)?.[1]?.replace(/\s*\{#[^}]+\}$/, '');
  }
  return { text: text || path.basename(docPath), link: `${prefix}/${docPath}` };
}

function remainingInSection(lang, section, listed) {
  const listedSet = new Set(listed);
  const dir = path.join(root, 'docs', section);
  if (!fs.existsSync(dir)) return [];
  return fs.readdirSync(dir)
    .filter(f => f.endsWith('.md'))
    .map(f => `docs/${section}/${f.slice(0, -3)}`)
    .filter(p => !listedSet.has(p))
    .sort()
    .map(p => docItem(lang, p));
}

function theme(lang) {
  const ja = lang === 'ja';
  const prefix = ja ? '/ja' : '';
  const item = (p, label) => docItem(lang, p, label);

  const gettingStartedList = [
    'docs/getting-started/why-sqlapp',
    'docs/getting-started/cookbook',
    'docs/getting-started/use-cases',
    'docs/getting-started/demo-tour',
    'docs/getting-started/offline-demo',
    'docs/getting-started/gradle-html-example',
    'docs/getting-started/offline-migration',
    'docs/getting-started/java-api',
    'docs/getting-started/maven',
    'docs/getting-started/command-api'
  ];

  const schemaList = [
    'docs/schema/html-documentation',
    'docs/schema/viewpoints',
    'docs/schema/model',
    'docs/schema/jdbc-metadata',
    'docs/schema/projections',
    'docs/gradle-plugin/schema-sql-and-html'
  ];

  const dataList = [
    'docs/data/test-data-generation',
    'docs/data/generator-reproducibility',
    'docs/data/sqlapp-jdbc',
    'docs/data/sqlapp-jdbc-vs-mybatis',
    'docs/data/jdbc-tree-data-session',
    'docs/data/jdbc-tree-data-cobol-migration-example',
    'docs/data/bulk-insert',
    'docs/data/merge-sql',
    'docs/data/jdbc-sql',
    'docs/data/converters',
    'docs/data/parquet',
    'docs/data/text-file-io'
  ];

  const migrationList = [
    'docs/migration/README',
    'docs/gradle-plugin/migration-models',
    'docs/gradle-plugin/direct-transfer',
    'docs/gradle-plugin/file-transfer',
    'docs/gradle-plugin/bulk-migration',
    'docs/migration/verification-and-recovery',
    'docs/migration/repair',
    'docs/migration/cutover',
    'docs/migration/jobs',
    'docs/migration/chunk-migration',
    'docs/migration/job-progress',
    'docs/migration/job-leases',
    'docs/migration/job-reports',
    'docs/gradle-plugin/migration-reports',
    'docs/migration/snapshot',
    'docs/gradle-plugin/snapshot',
    'docs/gradle-plugin/database-migration-assessment',
    'docs/gradle-plugin/access-oracle-migration-assessment',
    'docs/gradle-plugin/access-sqlserver-migration-assessment',
    'docs/gradle-plugin/oracle-migration-assessment',
    'docs/migration/assessment-mapping',
    'docs/migration/access-initial-load',
    'docs/migration/oracle-data-pump-assessment',
    'docs/gradle-plugin/normalization-and-legacy-migration'
  ];

  const gradleCiList = [
    'docs/gradle-plugin/README',
    'docs/gradle-plugin/getting-started',
    'docs/gradle-plugin/kotlin-dsl',
    'docs/gradle-plugin/task-reference',
    'docs/gradle-plugin/versioned-migrations',
    'docs/gradle-plugin/ddl-risk-diagnostics',
    'docs/gradle-plugin/schema-drift',
    'docs/gradle-plugin/ddl-rehearsal',
    'docs/gradle-plugin/ci-sarif',
    'docs/gradle-plugin/java-schema',
    'docs/gradle-plugin/column-renames',
    'docs/gradle-plugin/partition-maintenance',
    'docs/gradle-plugin/custom-tasks-and-migrations',
    'docs/gradle-plugin/example-project',
    'docs/gradle-plugin/troubleshooting'
  ];

  const allListed = [
    ...gettingStartedList,
    ...schemaList,
    ...dataList,
    ...migrationList,
    ...gradleCiList
  ];

  return {
    nav: [
      { text: ja ? 'はじめる' : 'Get started', link: `${prefix}/start` },
      { text: ja ? 'デモ' : 'Live demos', link: `${prefix}/demos` },
      { text: ja ? 'ガイド' : 'Guides', link: `${prefix}/docs/README` },
      { text: ja ? '対応DB' : 'Databases', link: `${prefix}/docs/compatibility` }
    ],
    sidebar: [
      {
        text: ja ? 'はじめに' : 'Start here',
        collapsed: false,
        items: [
          { text: ja ? '2タスクではじめる' : 'Quick start', link: `${prefix}/start` },
          { text: ja ? '実際の生成物（Live Demo）' : 'Live demos', link: `${prefix}/demos` },
          ...gettingStartedList.map(p => item(p))
        ]
      },
      {
        text: ja ? 'ドキュメント・ER図・Schema' : 'Documentation & Schema',
        collapsed: false,
        items: [
          ...schemaList.map(p => item(p)),
          ...remainingInSection(lang, 'schema', allListed)
        ]
      },
      {
        text: ja ? 'テストデータ生成・Javaデータアクセス' : 'Test data & Java access',
        collapsed: false,
        items: [
          ...dataList.map(p => item(p)),
          ...remainingInSection(lang, 'data', allListed)
        ]
      },
      {
        text: ja ? 'データ移行・モダナイゼーション' : 'Data migration & modernization',
        collapsed: true,
        items: [
          ...migrationList.map(p => item(p)),
          { text: ja ? 'デスクトップGUI（sqlapp-swing）' : 'Desktop GUI (sqlapp-swing)', link: `${prefix}/sqlapp-swing/README` },
          ...remainingInSection(lang, 'migration', allListed)
        ]
      },
      {
        text: ja ? 'Gradle Plugin・スキーマ変更チェック' : 'Gradle plugin & CI checks',
        collapsed: true,
        items: [
          ...gradleCiList.map(p => item(p)),
          ...remainingInSection(lang, 'gradle-plugin', allListed)
        ]
      },
      {
        text: ja ? 'リファレンス' : 'Reference',
        collapsed: true,
        items: [
          item('docs/compatibility', ja ? '対応DBと検証状況' : 'Compatibility and evidence'),
          item('docs/artifacts', ja ? '成果物と依存関係' : 'Artifacts and dependencies'),
          item('docs/logging-and-diagnostics'),
          item('docs/upgrading'),
          item('docs/releases/README', ja ? 'リリースノート' : 'Release notes')
        ]
      },
      {
        text: ja ? '開発者・コントリビューター向け' : 'For contributors',
        collapsed: true,
        items: [
          item('docs/development/README'),
          item('docs/development/architecture'),
          item('docs/development/build-and-test'),
          item('docs/development/design-principles'),
          item('docs/development/roadmap'),
          item('docs/development/ai-guide')
        ]
      }
    ],
    outline: { label: ja ? 'このページの内容' : 'On this page', level: [2, 3] },
    docFooter: { prev: ja ? '前のページ' : 'Previous page', next: ja ? '次のページ' : 'Next page' },
    returnToTopLabel: ja ? '先頭に戻る' : 'Return to top',
    sidebarMenuLabel: ja ? 'メニュー' : 'Menu',
    darkModeSwitchLabel: ja ? 'テーマ' : 'Appearance',
    langMenuLabel: ja ? '言語を変更' : 'Change language',
    socialLinks: [{ icon: 'github', link: 'https://github.com/sqlapp/sqlapp' }]
  };
}

export default defineConfig({
  title: 'sqlapp',
  description: 'One Schema model for deep ER documentation, relational test-data generation, verified data migration, and pre-deploy schema checks across 30 database dialects.',
  base,
  markdown: {
    anchor: {
      // Preserve GitHub's existing heading URLs, including numeric headings and
      // punctuation such as GRANT/REVOKE, instead of VitePress's default slugs.
      slugify: text => text.replace(/\[([^\]]+)\]\([^)]+\)/g, '$1').replace(/<[^>]+>/g, '').toLowerCase().replace(/[^\p{L}\p{N} _-]/gu, '').replace(/ /g, '-')
    },
    config(md) {
      const original = md.renderer.rules.fence;
      md.renderer.rules.fence = (tokens, index, options, env, self) => {
        if (tokens[index].info.trim() === 'mermaid') {
          return `<Mermaid code="${encodeURIComponent(tokens[index].content)}" />`;
        }
        return original(tokens, index, options, env, self);
      };
    }
  },
  srcExclude: ['public/**', '**/node_modules/**'],
  // VitePress assumes unknown file extensions are pages. Permit only real static
  // files; the output checker verifies their emitted links and the base path.
  ignoreDeadLinks: [url => {
    const relative = url.replace(/^\/sqlapp\//, '').replace(/^\//, '');
    const target = path.resolve(root, 'public', relative);
    const publicRoot = path.resolve(root, 'public') + path.sep;
    return target.startsWith(publicRoot) && [target, target + '.html'].some(f => fs.existsSync(f) && fs.statSync(f).isFile());
  }],
  locales: {
    root: { label: 'English', lang: 'en', themeConfig: theme('en') },
    ja: { label: '日本語', lang: 'ja', title: 'sqlapp', description: 'ひとつのSchemaモデルで、RDB固有オブジェクトまで押さえたHTML・ER図、リレーション付き大量テストデータ生成、検証付きデータ移行、適用前のスキーマチェックまで。', themeConfig: theme('ja') }
  },
  themeConfig: {
    search: { provider: 'local', options: { miniSearch: { options: {
      tokenize: text => Array.from(new Intl.Segmenter('ja', { granularity: 'word' }).segment(text.normalize('NFKC')), item => item.segment).filter(word => /[\p{L}\p{N}]/u.test(word))
    } }, locales: { ja: { translations: {
      button: { buttonText: '検索', buttonAriaLabel: 'ドキュメントを検索' },
      modal: { noResultsText: '検索結果がありません', resetButtonTitle: '検索をクリア', footer: { selectText: '選択', navigateText: '移動', closeText: '閉じる' } }
    } } } } }
  },
  sitemap: { hostname: origin + base },
  transformHead({ pageData }) {
    if (pageData.relativePath === '404.md') return [];
    const route = pageData.relativePath.replace(/\.md$/, '.html').replace(/index\.html$/, '');
    const english = route.replace(/^ja\//, '');
    const url = origin + base + route;
    return [
      ['link', { rel: 'canonical', href: url }],
      ['link', { rel: 'alternate', hreflang: 'en', href: origin + base + english }],
      ['link', { rel: 'alternate', hreflang: 'ja', href: origin + base + 'ja/' + english }],
      ['meta', { property: 'og:title', content: `${pageData.title} | sqlapp` }],
      ['meta', { property: 'og:description', content: pageData.description || 'One Schema model for deep ER documentation, relational test-data generation, verified data migration, and pre-deploy schema checks.' }],
      ['meta', { property: 'og:type', content: 'website' }],
      ['meta', { property: 'og:url', content: url }]
    ];
  }
});
