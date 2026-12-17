import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const source = path => readFileSync('src/' + path, 'utf8');
const template = page => source('pages/' + page + '/index.wxml');

test('loading indicators reserve layout immediately but stay invisible for fast reads', () => {
  for (const file of ['app.wxss', 'components/studio-tasks/index.wxss']) {
    assert.match(source(file), /@import "[./]+loading\.wxss"/);
  }
  const css = source('loading.wxss');
  for (const selector of ['.lm-skeleton', '.lm-loading']) {
    const rule = css.split(selector + ' {')[1]?.split('}')[0];
    assert.match(rule, /opacity:\s*0;/);
    assert.match(rule, /animation:[^;]*200ms/);
  }
  assert.match(css, /\.lm-loading::before\s*\{[^}]*border-top-color:/);
  assert.match(css, /\.lm-loading--more\s*\{[^}]*min-height:\s*44px/);
  assert.match(css, /prefers-reduced-motion:\s*reduce/);
});

test('profile placeholders are limited to the initial read and leave errors and saves accessible', () => {
  const me = template('me');
  assert.match(me, /wx:if="{{[^"]*!account[^"]*}}"[^>]*role="status"/);
  assert.doesNotMatch(me, /加载中/);
  for (const page of ['me', 'profile']) {
    const markup = template(page);
    assert.match(markup, /lm-skeleton-line/);
    assert.match(markup, /bind:tap="load"/);
  }
  assert.match(template('profile'), /bind:tap="save"[^>]*loading=|loading=[^>]*bind:tap="save"/);
});

test('detail views use a content spinner and paged lists keep their retry and more controls', () => {
  for (const page of ['design-create', 'design-detail', 'outfit-detail', 'change-password']) {
    assert.match(template(page), /class="lm-loading"[^>]*role="status"/);
  }
  for (const page of ['people', 'measurement-history']) {
    assert.match(template(page), /lm-loading--more/);
    assert.match(template(page), /加载更多/);
    assert.match(template(page), /重试|重新加载/);
  }
});
