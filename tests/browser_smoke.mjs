import { createRequire } from 'node:module';
const require = createRequire('/tmp/dispatch-browser/package.json');
const { chromium } = require('playwright');

const browser = await chromium.launch({
  executablePath: process.env.CHROME_PATH || '/usr/bin/google-chrome',
  headless: true,
  args: ['--no-sandbox']
});
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
const errors = [];
page.on('pageerror', error => errors.push(error.message));
try {
  await page.goto('http://127.0.0.1:8080/');
  await page.getByText('LIVE DATABASE · DEMO PAYLOADS', { exact: true }).waitFor();
  await page.locator('#clock').filter({ hasText: 'DB ' }).waitFor();
  await page.getByRole('button', { name: 'New job', exact: true }).click();
  await page.locator('input[name="name"]').fill('Browser smoke job');
  await page.getByRole('button', { name: 'Create job', exact: true }).click();
  await page.waitForURL(/#job\/job-\d+$/);
  await page.locator('h1 .badge').filter({ hasText: 'running' }).waitFor({ timeout: 20000 });
  await page.getByRole('button', { name: 'Complete attempt', exact: true }).click();
  await page.locator('h1 .badge').filter({ hasText: 'succeeded' }).waitFor({ timeout: 20000 });
  const id = Number(new URL(page.url()).hash.split('job-').at(-1));
  const response = await page.request.get('http://127.0.0.1:8080/jobs/' + id);
  const detail = await response.json();
  if (detail.job.state !== 'succeeded' || detail.attempts.length !== 1) {
    throw new Error('The API does not match the rendered completed job');
  }
  await page.screenshot({ path: 'dispatch-browser-smoke.png', fullPage: true });
  for (const [linkName, heading] of [['Jobs', 'Jobs'], ['Workers', 'Workers'],
    ['Dead-letter queue', 'Dead-letter queue'], ['Overview', 'Overview']]) {
    await page.locator('nav').getByRole('link', { name: new RegExp(linkName) }).click();
    await page.getByRole('heading', { name: heading, exact: true }).waitFor();
  }
  if (errors.length) throw new Error(errors.join('\n'));
  console.log('PASS live browser created and completed a persisted job; all five pages rendered');
} finally {
  await browser.close();
}
