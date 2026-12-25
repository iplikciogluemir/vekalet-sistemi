import assert from 'node:assert/strict';
import test from 'node:test';
import { environment as devEnv } from './src/environments/environment.ts';
import { environment as prodEnv } from './src/environments/environment.prod.ts';

test('production environment strips all demo credentials and localhost URLs', () => {
  assert.equal(prodEnv.production, true);
  assert.equal(prodEnv.showDemoCredentials, false);
  assert.equal(prodEnv.defaultDemoPassword, '');
  assert.equal(prodEnv.demoAccounts.length, 0);
  assert.equal(prodEnv.devToolLinks.length, 0);
});

test('development environment exposes local demo hints only in dev mode', () => {
  assert.equal(devEnv.production, false);
  assert.equal(devEnv.showDemoCredentials, true);
  assert.ok(devEnv.demoAccounts.length >= 4);
});
