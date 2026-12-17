import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const app = JSON.parse(readFileSync('src/app.json', 'utf8'));
const styles = readFileSync('src/app.wxss', 'utf8');
const page = styles.match(/\bpage\s*\{([^}]+)\}/)[1];
const tokens = new Map([...page.matchAll(/(--[\w-]+):\s*([^;]+);/g)].map(([, key, value]) => [key, value]));

function color(key) {
  const value = tokens.get(key);
  assert.ok(value, `Missing global token ${key}`);
  const ref = value.match(/^var\((--[\w-]+)\)$/);
  if (ref) return color(ref[1]);
  assert.match(value, /^#[\da-f]{6}$/i);
  return value.toLowerCase();
}

function luminance(hex) {
  const [r, g, b] = hex.slice(1).match(/../g).map(pair => {
    const c = parseInt(pair, 16) / 255;
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  });
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

function checkContrast(foreground, background) {
  const fg = luminance(color(foreground));
  const bg = luminance(color(background));
  const ratio = (Math.max(fg, bg) + 0.05) / (Math.min(fg, bg) + 0.05);
  assert.ok(ratio >= 4.5, `${foreground} on ${background} has contrast ${ratio.toFixed(2)}`);
}

test('native navigation matches the mint page and tab colors', () => {
  assert.equal(color('--lm-background'), '#f5fcfa');
  assert.equal(color('--lm-surface'), '#ffffff');
  assert.equal(color('--lm-muted'), '#596d6e');
  assert.equal(color('--lm-primary'), '#007765');
  assert.equal(app.window.backgroundColor, color('--lm-background'));
  assert.equal(app.window.navigationBarBackgroundColor, color('--lm-background'));
  assert.equal(app.tabBar.backgroundColor, color('--lm-surface'));
  assert.equal(app.tabBar.selectedColor, color('--lm-primary'));
  assert.equal(app.tabBar.color, color('--lm-muted'));
});

test('solid primary buttons share readable mint styles with and without lm-button', () => {
  assert.equal(color('--td-button-primary-bg-color'), '#50e3bc');
  assert.equal(color('--td-button-primary-color'), '#073f38');
  assert.doesNotMatch(styles.replace(page, ''), /--td-button-primary-color\s*:/);
  const prefix = '--td-button-primary-';
  for (const [text, background, border] of [
    ['color', 'bg-color', 'border-color'],
    ['color', 'active-bg-color', 'active-border-color'],
    ['disabled-color', 'disabled-bg', 'disabled-border-color']
  ]) {
    assert.equal(color(prefix + border), color(prefix + background));
    checkContrast(prefix + text, prefix + background);
  }
});

test('text and outline brand color, hints and errors stay readable on light surfaces', () => {
  assert.equal(color('--lm-text'), '#172f30');
  assert.equal(color('--td-brand-color'), color('--lm-primary'));
  for (const background of ['--lm-background', '--lm-surface', '--lm-soft']) {
    for (const text of ['--lm-text', '--lm-muted', '--td-brand-color']) checkContrast(text, background);
  }
  checkContrast('--lm-muted', '--lm-image-background');
  checkContrast('--lm-error', '--lm-error-background');
});
