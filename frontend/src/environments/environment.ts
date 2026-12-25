import type { AppEnvironment } from './environment.model';

export const environment: AppEnvironment = {
  production: false,
  showDemoCredentials: true,
  defaultDemoUsername: 'tl',
  defaultDemoPassword: 'Demo1234!',
  demoAccounts: [
    { username: 'admin', label: 'ADMIN · Rol & Hesap', cssClass: 'adm' },
    { username: 'tl', label: 'TEAM_LEAD · Vekalet Veren', cssClass: 'tl' },
    { username: 'po', label: 'PO · Vekalet Alan', cssClass: 'po' },
    { username: 'user', label: 'USER · Kısıt Testi', cssClass: 'usr' },
  ],
  devToolLinks: [
    { label: 'Swagger UI', url: 'http://127.0.0.1:8080/swagger-ui.html' },
    { label: 'H2 Console', url: 'http://127.0.0.1:8080/h2-console' },
    { label: 'Neo4j Browser', url: 'http://127.0.0.1:7474' },
    { label: 'Kibana Paneli', url: 'http://127.0.0.1:5601/app/dashboards#/view/vekalet-takip' },
  ],
};
