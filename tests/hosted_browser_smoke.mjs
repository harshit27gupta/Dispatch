import assert from 'node:assert/strict';
import { createRequire } from 'node:module';

const require = createRequire('/tmp/dispatch-browser/package.json');
const { chromium } = require('playwright');
const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || '/usr/bin/google-chrome',
  headless: true,
  args: ['--no-sandbox'],
});
try {
  const page = await browser.newPage();
  await page.goto('http://127.0.0.1:18080/');
  await page.getByText('Hosted read-only demo:', { exact: true }).waitFor();
  await page.locator('#clock').filter({ hasText: 'DB ' }).waitFor();
  assert.equal(await page.getByRole('button', { name: 'New job', exact: true }).isEnabled(), false);
  await page.getByRole('link', { name: /Hosted recovery demonstration/ }).click();
  await page.locator('h1 .badge').filter({ hasText: 'succeeded' }).waitFor();
  await page.getByText('result rejected', { exact: true }).waitFor();
  await page.getByText('Attempt 2', { exact: false }).waitFor();
  await page.screenshot({ path: 'dispatch-hosted-gateway.png', fullPage: true });
  console.log('PASS public console shows real recovery timeline and read-only controls');
} finally {
  await browser.close();
}
