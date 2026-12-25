import { test, expect } from '@playwright/test';

const BASE = process.env['E2E_BASE_URL'] || 'http://127.0.0.1:4200';

test.describe('Vekalet Sistemi Enterprise E2E Journey', () => {
  test('TEAM_LEAD login, delegation check, protected action, and logout', async ({ page }) => {
    await page.goto(BASE);
    await expect(page.getByRole('heading', { name: 'Merkezi Vekalet Yönetimi Sistemi' })).toBeVisible();

    await page.locator('input[name="username"]').fill('tl');
    await page.locator('input[name="password"]').fill(process.env['E2E_DEMO_PASSWORD'] || 'Demo1234!');
    await page.getByRole('button', { name: /JWT ile Giriş Yap/i }).click();

    await expect(page.getByText('Neo4j Yetki ve Vekalet Grafiği')).toBeVisible({ timeout: 15_000 });
    await page.getByRole('button', { name: /Neo4j Cypher ile Yetki Sorgula/i }).click();
    await expect(page.getByText(/Kaynak:/)).toBeVisible();

    await page.getByRole('button', { name: /Korumalı İşlemi Çalıştır/i }).click();
    await expect(page.getByText(/ONAYLANDI/)).toBeVisible();

    await page.getByRole('button', { name: 'Çıkış' }).click();
    await expect(page.getByRole('button', { name: /JWT ile Giriş Yap/i })).toBeVisible();
  });
});
